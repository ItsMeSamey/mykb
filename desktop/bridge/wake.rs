use socket2::{Domain,Socket,SockAddr,Type};
use std::{io::{self,Read,Write},net::{Shutdown,TcpStream},os::fd::{AsFd,OwnedFd},os::unix::net::UnixStream,path::Path,process::{Command,Stdio},time::{Duration,Instant},thread};
fn exact_ack(peer:&mut impl Read)->io::Result<bool>{
    let mut byte=[0u8;1];
    if peer.read(&mut byte)?!=1 || byte[0]!=1{return Ok(false);}
    Ok(peer.read(&mut byte)?==0)
}
fn notify(path:&Path,timeout:Duration)->io::Result<()> {
    let connector=Socket::new(Domain::UNIX,Type::STREAM,None)?;
    connector.connect_timeout(&SockAddr::unix(path)?,timeout)?;
    let fd:OwnedFd=connector.into();
    let mut peer=UnixStream::from(fd);
    peer.set_read_timeout(Some(timeout))?;peer.set_write_timeout(Some(timeout))?;
    peer.write_all(b"wake")?;
    if !exact_ack(&mut peer)?{return Err(io::Error::other("Local keyboard did not acknowledge wake"));}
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
    client.set_read_timeout(Some(Duration::from_secs(2)))?;
    client.set_write_timeout(Some(Duration::from_secs(2)))?;
    if !exact_ack(&mut client)? {return Err(io::Error::other("Invalid wake frame"));}
    publish()?;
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
    #[test] fn exact_frames(){assert!(exact_ack(&mut &b"\x01"[..]).unwrap());for b in [&b""[..],&b"\x00"[..],&b"\x01\x02"[..]]{assert!(!exact_ack(&mut &b[..]).unwrap());}}
}
