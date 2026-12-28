use centeral_sdk::{Client,protocol::{Target,TunnelTransport}};
const ID:&str="mykb";
#[tokio::main(flavor="current_thread")]
async fn main() -> Result<(), Box<dyn std::error::Error>> {
    let c=Client::connect("dev.mykb").await?.pin_provider_generation().await?;
    match std::env::args().nth(1).as_deref() {
        Some("check") => {
            let devices=c.devices().await?;
            println!("Linked Android devices: {}",devices.iter().filter(|d| !d.revoked && !d.current && d.platform.to_lowercase().contains("android")).count());
        }
        Some("open") => {
            c.register_app("mykb",vec!["mykb.sync".into()]).await?;
            let r=c.register_tunnel(ID,"mykb",TunnelTransport::Tcp,"127.0.0.1",41657).await?;
            if r.port!=41657 || r.host!="127.0.0.1" || !r.allowed.is_empty() {
                return Err("Unexpected Centeral publication".into());
            }
            let mut input=String::new();
            std::io::stdin().read_line(&mut input)?;
            let proof=input.trim();
            if proof.len()!=128 || !proof.bytes().all(|c|c.is_ascii_hexdigit()){return Err("Missing session binding".into())}
            let (tx,rx)=std::sync::mpsc::channel();
            std::thread::spawn(move||{
                let _=std::io::stdin().read_line(&mut String::new());
                let _=tx.send(());
            });
            println!("Ready");
            let mut last=std::collections::HashMap::new();
            loop {
                let devices=c.devices().await?;
                let own=devices.iter().find(|d|d.current && !d.revoked).ok_or("No local device")?;
                let msg=format!("{}:{}",own.id,proof);
                let peers=devices.iter().filter(|d|!d.revoked && !d.current && d.platform.to_lowercase().contains("android"));
                for d in peers {
                    if last.get(&d.id).is_some_and(|t:&std::time::Instant|t.elapsed().as_secs()<120){continue}
                    let target=Target::Device{device_id:d.id.clone()};
                    if c.send_message(target,"mykb.sync",msg.as_bytes().to_vec()).await.is_ok(){
                        last.insert(d.id.clone(),std::time::Instant::now());
                    }
                }
                if rx.recv_timeout(std::time::Duration::from_secs(4)).is_ok(){break}
            }
            c.remove_tunnel(ID).await?;
        }
        _=>return Err("Expected check or open".into()),
    }
    Ok(())
}
