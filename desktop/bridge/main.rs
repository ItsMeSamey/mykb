mod dispatch;
mod wake;
fn main(){
    use dispatch::Role;
    let mut argv=std::env::args_os().collect::<Vec<_>>();
    let Some(role)=dispatch::role(&argv[1..]) else { eprintln!("Usage: mykb [--version|--background|--float|ime|wake socket|wake change|with PROGRAM ...]");std::process::exit(64); };
    let result:Result<i32,Box<dyn std::error::Error>>=match role {
        Role::Version=>{println!("mykb {}",env!("CARGO_PKG_VERSION"));Ok(0)},
        Role::Gui|Role::Ime=>{let ime=role==Role::Ime;if ime{argv.remove(1);}dispatch::qt(ime,argv).map_err(Into::into)},
        Role::WakeSocket|Role::WakeChange=>wake::run(role==Role::WakeSocket).map(|_|0).map_err(Into::into),
        Role::With=>Err(dispatch::with(&argv[2..]).into()),
    };
    match result{Ok(code)=>std::process::exit(code),Err(e)=>{eprintln!("mykb: {e}");std::process::exit(1);}}
}
