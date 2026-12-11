#[path = "../npk.rs"]
#[rustfmt::skip]
mod npk;

fn main() {
    let args: Vec<String> = std::env::args().skip(1).collect();
    if let Err(error) = npk::run(&args) {
        eprintln!("npk: {error}");
        std::process::exit(1);
    }
}
