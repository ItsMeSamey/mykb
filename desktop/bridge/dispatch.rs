use std::{ffi::{c_char,c_int,c_void,CStr,CString,OsString},io,os::unix::ffi::OsStrExt,process::Command};
use std::os::unix::process::CommandExt;
const GUI_DSO:&CStr=c"/usr/lib/mykb/libmykb-desktop.so";
const ASSETS:&str="/usr/share/mykb/assets";
const PLUGINS:&str="/usr/lib/mykb/plugins";

#[derive(Debug,Copy,Clone,PartialEq,Eq)]
pub enum Role { Version, Gui, Ime, WakeSocket, WakeChange, With }
pub fn role(args:&[OsString])->Option<Role>{
    use Role::*;
    match args {
        []=>Some(Gui),
        [v] if v=="--version"=>Some(Version),
        [v] if v=="--background" || v=="--float"=>Some(Gui),
        [a,_] if a=="--icon"=>Some(Gui),
        [v] if v=="ime"=>Some(Ime),
        [a,b] if a=="wake" && b=="socket"=>Some(WakeSocket),
        [a,b] if a=="wake" && b=="change"=>Some(WakeChange),
        [a,b,..] if a=="with" && !b.is_empty()=>Some(With),
        _=>None,
    }
}
#[link(name="dl")]
unsafe extern "C" {
    fn dlopen(path:*const c_char,flags:c_int)->*mut c_void;
    fn dlsym(handle:*mut c_void,symbol:*const c_char)->*mut c_void;
    fn dlerror()->*const c_char;
}
fn loader_error()->io::Error{
    let p=unsafe{dlerror()};
    io::Error::other(if p.is_null(){"MyKB desktop support is unavailable".into()}else{unsafe{CStr::from_ptr(p)}.to_string_lossy().into_owned()})
}
// The DSO stays loaded until exit: Qt may retain callbacks/static objects.
// Only the GUI/IME roles enter this function. The wake roles have no Qt dependency.
pub fn qt(ime:bool,argv:Vec<OsString>)->io::Result<i32>{
    let mut args=Vec::with_capacity(argv.len());
    for a in argv {args.push(CString::new(a.as_os_str().as_bytes())?.into_bytes_with_nul());}
    let mut pointers:Vec<*mut c_char>=args.iter_mut().map(|a|a.as_mut_ptr().cast::<c_char>()).collect();
    pointers.push(std::ptr::null_mut());
    let symbol=if ime{c"mykb_ime_main"}else{c"mykb_gui_main"};
    let handle=unsafe{dlopen(GUI_DSO.as_ptr(),2)}; // RTLD_NOW|RTLD_LOCAL
    if handle.is_null(){return Err(loader_error());}
    let entry=unsafe{dlsym(handle,symbol.as_ptr())};
    if entry.is_null(){return Err(loader_error());}
    let call:unsafe extern "C" fn(c_int,*mut *mut c_char)->c_int=unsafe{std::mem::transmute(entry)};
    Ok(unsafe{call((pointers.len()-1) as c_int,pointers.as_mut_ptr())})
}
pub fn with(args:&[OsString])->io::Error{
    let mut plugins=vec![std::path::PathBuf::from(PLUGINS)];
    if let Some(p)=std::env::var_os("QT_PLUGIN_PATH"){plugins.extend(std::env::split_paths(&p));}
    let plugin_path=match std::env::join_paths(plugins){Ok(p)=>p,Err(e)=>return io::Error::other(e)};
    Command::new(&args[0]).args(&args[1..]).env("MYKB_ASSETS",ASSETS)
        .env("QT_PLUGIN_PATH",plugin_path).env("QT_QPA_GENERIC_PLUGINS","mykb").exec()
}
#[cfg(test)]
mod tests {
    use super::*;
    fn p(v:&[&str])->Option<Role>{role(&v.iter().map(OsString::from).collect::<Vec<_>>())}
    #[test] fn exact_roles(){
        assert_eq!(p(&[]),Some(Role::Gui));assert_eq!(p(&["--version"]),Some(Role::Version));assert_eq!(p(&["--background"]),Some(Role::Gui));
        assert_eq!(p(&["ime"]),Some(Role::Ime));
        assert_eq!(p(&["wake","socket"]),Some(Role::WakeSocket));assert_eq!(p(&["with","example","a"]),Some(Role::With));
        for bad in [&["ime","x"][..],&["sync"],&["sync","offer"],&["sync","register"],&["wake","socket","x"],&["--test"],&["--icon"],&["with"],&["register"]]{assert_eq!(p(bad),None);}
    }
}
