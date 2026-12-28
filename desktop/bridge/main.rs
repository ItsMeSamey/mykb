use centeral_sdk::{Client, protocol::{Target,TunnelTransport}};
use std::io;
#[tokio::main(flavor="current_thread")]
async fn main()->Result<(),Box<dyn std::error::Error>> {
    let c=Client::connect("dev.mykb").await?.pin_provider_generation().await?;
    match std::env::args().nth(1).as_deref() {
        Some("register")=>{
            c.register_app("mykb",vec!["mykb.sync".into()]).await?;
            for (id,port) in [("mykb-wake",41658),("mykb",41657)] {
                let r=c.register_tunnel(id,"mykb",TunnelTransport::Tcp,"127.0.0.1",port).await?;
                if r.port!=port || r.host!="127.0.0.1" || !r.allowed.is_empty(){return Err("Unexpected tunnel".into())}
            }
        }
        Some("offer")=>{
            let mut line=String::new();
            io::stdin().read_line(&mut line)?;
            let proof=line.trim();
            if proof.len()!=128 || !proof.bytes().all(|c|c.is_ascii_hexdigit()){return Err("Invalid session".into())}
            let devices=c.devices().await?;
            let own=devices.iter().find(|d|d.current && !d.revoked).ok_or("No local device")?;
            let msg=format!("{}:{}",own.id,proof);
            let mut sent=false;
            for d in devices.iter().filter(|d|!d.revoked && !d.current && d.platform.to_lowercase().contains("android")){
                let target=Target::Device{device_id:d.id.clone()};
                sent |= c.send_message(target,"mykb.sync",msg.as_bytes().to_vec()).await.is_ok();
            }
            if !sent{return Err("No linked phone available".into())}
        }
        _=>return Err("Expected register or offer".into()),
    }
    Ok(())
}
