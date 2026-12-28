use centeral_sdk::{Client,protocol::TunnelTransport};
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
            println!("Ready");
            let mut input=String::new();
            std::io::stdin().read_line(&mut input)?;
            c.remove_tunnel(ID).await?;
        }
        _=>return Err("Expected check or open".into()),
    }
    Ok(())
}
