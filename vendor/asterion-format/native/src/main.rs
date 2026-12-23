use asterion_store::{canonical, Package};
fn main() -> Result<(), Box<dyn std::error::Error>> {
    let a: Vec<String> = std::env::args().skip(1).collect();
    if a.len() < 2 {
        return Err("usage: new FILE ID [PROFILE] | duplicate FILE DESTINATION | inspect FILE | object FILE ID | range FILE ID START END".into());
    }
    if a[0] == "new" && (3..=4).contains(&a.len()) {
        println!(
            "{}",
            Package::create_blank(
                std::path::Path::new(&a[1]),
                &a[2],
                a.get(3).map_or("intelligence", String::as_str)
            )?
        );
        return Ok(());
    }
    if a[0] == "duplicate" && a.len() == 3 {
        let p = Package::open(&a[1])?;
        println!("{}", p.duplicate(std::path::Path::new(&a[2]), &p.head("main")?)?);
        return Ok(());
    }
    if a[0] == "migrate" && a.len() >= 3 {
        let files = a[2..]
            .iter()
            .map(std::path::PathBuf::from)
            .collect::<Vec<_>>();
        println!(
            "{}",
            asterion_store::migrate::graph(&files, std::path::Path::new(&a[1]))?
        );
        return Ok(());
    }
    if a[0] == "compile" && a.len() >= 3 {
        let deps = a[3..]
            .iter()
            .map(Package::open)
            .collect::<Result<Vec<_>, _>>()?;
        println!(
            "{}",
            asterion_store::compiler::compile(
                &std::fs::read_to_string(&a[1])?,
                std::path::Path::new(&a[2]),
                &deps
            )?
        );
        return Ok(());
    }
    if a[0] == "rpc" || a[0] == "render" {
        use asterion_store::{scene, session::Session};
        use std::{
            io::BufRead,
            path::{Path, PathBuf},
            sync::atomic::AtomicBool,
        };
        let mut deps = vec![];
        let mut edit = false;
        let mut wasm = false;
        let mut it = a.iter().skip(2);
        let output = if a[0] == "render" {
            Some(it.next().ok_or("missing output PNG")?)
        } else {
            None
        };
        for token in it {
            match token.as_str() {
                "--edit" => edit = true,
                "--wasm" => wasm = true,
                _ => deps.push(PathBuf::from(token)),
            }
        }
        let mut session = Session::open(Path::new(&a[1]), &deps, edit, wasm)?;
        let cancel = AtomicBool::new(false);
        for line in std::io::stdin().lock().lines() {
            let line = line?;
            if line.len() > 4 << 20 {
                return Err("E_LIMIT: request".into());
            }
            let result = serde_json::from_str(&line)
                .map_err(Into::into)
                .and_then(|q| session.request(&q, &cancel));
            match result {
                Ok(value) => println!("{}", serde_json::json!({"ok":value})),
                Err(e) => println!("{}", serde_json::json!({"error":e.to_string()})),
            }
            std::io::Write::flush(&mut std::io::stdout())?;
        }
        if let Some(path) = output {
            let f = scene::render(&session, 920, 560, &cancel)?;
            if let Some(e) = f.diagnostic {
                return Err(e.into());
            }
            f.pixels.save_png(path)?
        }
        return Ok(());
    }
    let p = Package::open(&a[1])?;
    let rev = p.head("main")?;
    match a[0].as_str() {
        "inspect" if a.len() == 2 => println!("{}", canonical(&p.manifest(&rev)?)?),
        "object" if a.len() == 3 => println!("{}", canonical(&p.object(&rev, &a[2])?)?),
        "run" if a.len() >= 4 => {
            let deps = a[4..]
                .iter()
                .map(Package::open)
                .collect::<Result<Vec<_>, _>>()?;
            let environment = asterion_store::executor::Environment::new(&p, &deps)?;
            println!(
                "{}",
                canonical(&environment.run(&a[2], &serde_json::from_str(&a[3])?, 0)?)?
            );
        }
        "range" if a.len() == 5 => p.range(
            &rev,
            &a[2],
            a[3].parse()?,
            a[4].parse()?,
            std::io::stdout().lock(),
        )?,
        _ => return Err("invalid command".into()),
    }
    Ok(())
}
