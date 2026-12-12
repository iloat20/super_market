//! `cargo xtask apk-verify` —— 取代 `tool/verify_apk.py`，让 CI 不必装 Python。
//!
//! ```text
//! cargo xtask apk-verify                       # 默认 APK
//! cargo xtask apk-verify --apk dist/x.apk      # 指定 APK
//! cargo xtask apk-verify --aapt2 C:/sdk/build-tools/36.0.0/aapt2.exe
//! ```

mod verify;

use std::path::PathBuf;
use std::process::ExitCode;

const USAGE: &str = "\
用法：
  cargo xtask apk-verify [--apk <path>] [--profile flutter|compose]
                        [--config <app_config.dart>]
                        [--combined-profile <baseline-prof.txt>]
                        [--aapt2 <path>] [--expect-target-sdk <n>]

默认 APK：build/app/outputs/flutter-apk/app-release.apk
退出码：0 全部通过；1 有失败或前置条件不满足（CI 直接用）。";

fn main() -> ExitCode {
    let mut opts = verify::Options::default();
    let mut args = std::env::args().skip(1).peekable();

    // 子命令可选：`apk-verify` 或直接给参数都行，减少 CI 里的迁移成本。
    if let Some(first) = args.peek() {
        match first.as_str() {
            "apk-verify" => {
                args.next();
            }
            "-h" | "--help" | "help" => {
                println!("{USAGE}");
                return ExitCode::SUCCESS;
            }
            other if !other.starts_with('-') => {
                eprintln!("未知子命令 `{other}`\n\n{USAGE}");
                return ExitCode::from(2);
            }
            _ => {}
        }
    }

    while let Some(arg) = args.next() {
        let mut take = |flag: &str| -> Option<String> {
            match args.next() {
                Some(v) if !v.starts_with("--") => Some(v),
                _ => {
                    eprintln!("{flag} 需要一个值");
                    None
                }
            }
        };
        match arg.as_str() {
            "--apk" => match take("--apk") {
                Some(v) => opts.apk = PathBuf::from(v),
                None => return ExitCode::from(2),
            },
            "--config" => match take("--config") {
                Some(v) => opts.config = PathBuf::from(v),
                None => return ExitCode::from(2),
            },
            "--combined-profile" => match take("--combined-profile") {
                Some(v) => opts.combined_profile = PathBuf::from(v),
                None => return ExitCode::from(2),
            },
            "--profile" => match take("--profile") {
                Some(v) => match verify::Profile::parse(&v) {
                    Some(p) => opts.profile = p,
                    None => {
                        eprintln!("--profile 只认 flutter / compose，收到 `{v}`");
                        return ExitCode::from(2);
                    }
                },
                None => return ExitCode::from(2),
            },
            "--aapt2" => match take("--aapt2") {
                Some(v) => opts.aapt2 = Some(PathBuf::from(v)),
                None => return ExitCode::from(2),
            },
            "--expect-target-sdk" => match take("--expect-target-sdk") {
                Some(v) => match v.parse::<u32>() {
                    Ok(n) => opts.expect_target_sdk = n,
                    Err(_) => {
                        eprintln!("--expect-target-sdk 需要一个整数，收到 `{v}`");
                        return ExitCode::from(2);
                    }
                },
                None => return ExitCode::from(2),
            },
            "-h" | "--help" => {
                println!("{USAGE}");
                return ExitCode::SUCCESS;
            }
            other => {
                eprintln!("未知参数 `{other}`\n\n{USAGE}");
                return ExitCode::from(2);
            }
        }
    }

    let report = verify::verify(&opts);
    for line in &report.lines {
        println!("{line}");
    }
    ExitCode::from(report.exit as u8)
}
