use std::{env, fs, io};

fn main() -> io::Result<()> {
    let args: Vec<_> = env::args_os().collect();
    let source = fs::read_to_string(&args[1])?;
    fs::write(&args[2], catalog_index::build(&source))
}

#[path = "../src/catalog_index.rs"]
mod catalog_index;
