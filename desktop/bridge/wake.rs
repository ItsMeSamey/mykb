use socket2::{Domain,Socket,SockAddr,Type};
use std::{io::{self,Read,Write},net::{Shutdown,TcpStream},os::fd::{AsFd,OwnedFd},os::unix::net::UnixStream,path::Path,process::{Command,Stdio},time::{Duration,Instant},thread};
// MySync's destination can connect before the authenticated Ready arrives.
// Its 20s admission deadline plus 12s post-Ready exchange permits this
// bounded ingress window. The caller's own exchange deadline is unchanged.
const INGRESS_LIMIT:Duration=Duration::from_secs(32);
const ACK_LIMIT:Duration=Duration::from_secs(2);
fn remaining(deadline:Instant)->io::Result<Duration>{
    let left=deadline.saturating_duration_since(Instant::now());
    if left.is_zero(){Err(io::Error::new(io::ErrorKind::TimedOut,"Wake deadline elapsed"))}else{Ok(left)}
}
fn exact_ack(mut read:impl FnMut(&mut [u8])->io::Result<usize>)->io::Result<bool>{
    let mut byte=[0u8;1];
    if read(&mut byte)?!=1 || byte[0]!=1{return Ok(false);}
    Ok(read(&mut byte)?==0)
}
fn receive_frame(client:&mut TcpStream,deadline:Instant)->io::Result<()> {
    let result=exact_ack(|byte|{
        client.set_read_timeout(Some(remaining(deadline)?))?;
        let count=client.read(byte)?;
        remaining(deadline)?;
        Ok(count)
    });
    match result {
        Ok(true)=>Ok(()),
        Ok(false)=>Err(io::Error::other("Invalid wake frame")),
        Err(e) if matches!(e.kind(),io::ErrorKind::WouldBlock|io::ErrorKind::TimedOut)=>
            Err(io::Error::new(io::ErrorKind::TimedOut,"Wake frame timed out")),
        Err(e)=>Err(e),
    }
}
fn notify(path:&Path,timeout:Duration)->io::Result<()> {
    let deadline=Instant::now()+timeout;
    let connector=Socket::new(Domain::UNIX,Type::STREAM,None)?;
    connector.connect_timeout(&SockAddr::unix(path)?,remaining(deadline)?)?;
    let fd:OwnedFd=connector.into();
    let mut peer=UnixStream::from(fd);
    peer.set_write_timeout(Some(remaining(deadline)?))?;
    peer.write_all(b"wake")?;
    if !exact_ack(|byte|{
        peer.set_read_timeout(Some(remaining(deadline)?))?;
        let count=peer.read(byte)?;
        remaining(deadline)?;
        Ok(count)
    })?{return Err(io::Error::other("Local keyboard did not acknowledge wake"));}
    Ok(())
}
fn absent(e:&io::Error)->bool{matches!(e.kind(),io::ErrorKind::ConnectionRefused|io::ErrorKind::NotFound)}
fn start_service()->io::Result<()> {
    let mut child=Command::new("/usr/bin/systemctl").args(["--user","start","mykb.service"])
        .stdin(Stdio::null()).stdout(Stdio::null()).spawn()?;
    let deadline=Instant::now()+Duration::from_secs(6);
    loop {
        if let Some(status)=child.try_wait()? {return if status.success(){Ok(())}else{Err(io::Error::other("Could not start mykb.service"))};}
        if Instant::now()>=deadline {let _=child.kill();let _=child.wait();return Err(io::Error::new(io::ErrorKind::TimedOut,"MyKB service start timed out"));}
        thread::sleep(Duration::from_millis(25));
    }
}
fn publish()->io::Result<()> {
    let runtime=std::env::var_os("XDG_RUNTIME_DIR").ok_or_else(||io::Error::other("Missing XDG_RUNTIME_DIR"))?;
    let path=Path::new(&runtime).join("dev.mykb.launch");
    match notify(&path,Duration::from_secs(1)) {Ok(())=>return Ok(()),Err(e) if absent(&e)=>{},Err(e)=>return Err(e)}
    let deadline=Instant::now()+Duration::from_secs(8);
    start_service()?;
    let mut delay=Duration::from_millis(50);
    loop {
        let left=deadline.saturating_duration_since(Instant::now());
        if left.is_zero(){return Err(io::Error::new(io::ErrorKind::TimedOut,"Local keyboard launcher did not start"));}
        match notify(&path,left.min(Duration::from_secs(1))) {Ok(())=>return Ok(()),Err(e) if absent(&e)=>{},Err(e)=>return Err(e)}
        thread::sleep(delay.min(left));delay=(delay*2).min(Duration::from_millis(200));
    }
}
pub fn run(socket:bool)->io::Result<()> {
    if !socket {thread::sleep(Duration::from_millis(2500));return publish();}
    // systemd Accept=yes supplies the connected stream on stdin. Duplicate the
    // owned descriptor safely; stdout is intentionally unused.
    let fd=io::stdin().as_fd().try_clone_to_owned()?;
    let mut client=TcpStream::from(fd);
    receive_frame(&mut client,Instant::now()+INGRESS_LIMIT)?;
    publish()?;
    client.set_write_timeout(Some(ACK_LIMIT))?;
    client.write_all(&[1])?;client.shutdown(Shutdown::Write)
}
#[cfg(test)] mod tests {
    use super::*;
    #[test] fn local_wire(){
        use std::os::unix::net::UnixListener;
        let socket=std::path::PathBuf::from(format!("wake-fixture-{}.sock",std::process::id()));
        let listener=UnixListener::bind(&socket).unwrap();
        let server=thread::spawn(move||{
            for reply in [&b"\x01"[..],&b"\x01\x02"[..]] {
                let (mut peer,_)=listener.accept().unwrap();
                let mut request=[0;4];peer.read_exact(&mut request).unwrap();assert_eq!(&request,b"wake");
                peer.write_all(reply).unwrap();peer.shutdown(Shutdown::Write).unwrap();
            }
        });
        assert!(notify(&socket,Duration::from_secs(1)).is_ok());
        assert!(notify(&socket,Duration::from_secs(1)).is_err());
        server.join().unwrap();std::fs::remove_file(socket).unwrap();
    }
    #[test] fn exact_frames(){
        fn check(mut bytes:&[u8])->bool{exact_ack(|byte|bytes.read(byte)).unwrap()}
        assert!(check(b"\x01"));for b in [&b""[..],&b"\x00"[..],&b"\x01\x02"[..]]{assert!(!check(b));}
    }
    #[test] fn ingress_uses_one_deadline_for_byte_and_fin(){
        use std::net::TcpListener;
        let listener=TcpListener::bind(("127.0.0.1",0)).unwrap();
        let sender=TcpStream::connect(listener.local_addr().unwrap()).unwrap();
        let (mut peer,_)=listener.accept().unwrap();
        let worker=thread::spawn(move||{
            let mut sender=sender;
            thread::sleep(Duration::from_millis(500));
            sender.write_all(&[1]).unwrap();
            thread::sleep(Duration::from_millis(750));
            sender.shutdown(Shutdown::Write).unwrap();
        });
        let result=receive_frame(&mut peer,Instant::now()+Duration::from_millis(1000));
        assert_eq!(result.unwrap_err().kind(),io::ErrorKind::TimedOut);
        worker.join().unwrap();
    }
}
