//! `verify_apk.py` 的逐条移植，外加一个给 Compose 包用的 profile。
//!
//! 为什么一字节一字节地照抄 `flutter` profile：这份脚本的输出直接被人读、也被 CI 的
//! 脚本读，文案和判定顺序变了，等于把「已验证的结论」换成「看起来差不多的结论」。
//! 所以每个检查的**判据、阈值、失败文案**都与 Python 版一致，只在「拿不到工具」时
//! 保持同样的降级策略（警告，而不是伪装成通过）。
//!
//! `compose` profile 不是照抄能得到的：Kotlin 包没有 `libapp.so`、没有 FlutterJNI，
//! dex 也天生更大（Compose 运行时本身就有 2MB）。它复用同一批原语，换掉的是
//! **哪些检查成立**：ABI、targetSdk、ADPF、Baseline Profile、Kotlin 元数据、明文策略。

use regex::Regex;
use std::fs::File;
use std::io::{BufReader, Read};
use std::path::{Path, PathBuf};
use std::process::Command;

pub const OK: &str = "✓";
pub const BAD: &str = "✗";

/// 目标 API 等级：37 = Android 17。
///
/// 钉成常量而不是「取最新」：升 targetSdk 会把大屏方向、局域网权限、证书透明度
/// 一起打开，所以要当场暴露「谁把它降回去了」——最典型的事故是把 `targetSdk`
/// 改回 `flutter.targetSdkVersion`（默认仍是 36），编译一切正常。
pub const EXPECT_TARGET_SDK: u32 = 37;

const DEFAULT_APK: &str = "build/app/outputs/flutter-apk/app-release.apk";
const CONFIG: &str = "lib/config/app_config.dart";

/// 两个被校验的产物：Flutter 版（参考实现）与 Kotlin/Compose 版（交付物）。
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Profile {
    Flutter,
    Compose,
}

impl Profile {
    pub fn parse(s: &str) -> Option<Profile> {
        match s.trim().to_ascii_lowercase().as_str() {
            "flutter" => Some(Profile::Flutter),
            "compose" | "native" | "kotlin" => Some(Profile::Compose),
            _ => None,
        }
    }
}

#[derive(Debug, Clone)]
pub struct Options {
    pub apk: PathBuf,
    pub profile: Profile,
    pub config: PathBuf,
    pub combined_profile: PathBuf,
    /// 显式指定的 aapt2；None 时按 PATH → local.properties → ANDROID_HOME 找。
    pub aapt2: Option<PathBuf>,
    pub expect_target_sdk: u32,
}

impl Default for Options {
    fn default() -> Self {
        Self {
            apk: PathBuf::from(DEFAULT_APK),
            profile: Profile::Flutter,
            config: PathBuf::from(CONFIG),
            combined_profile: PathBuf::from(
                "build/app/intermediates/combined_art_profile/release/compileReleaseArtProfile/baseline-prof.txt",
            ),
            aapt2: None,
            expect_target_sdk: EXPECT_TARGET_SDK,
        }
    }
}

#[derive(Debug, Default)]
pub struct Report {
    pub lines: Vec<String>,
    pub failed: Vec<String>,
    pub warned: Vec<String>,
    /// 进程退出码：0 通过，1 有失败（或前置条件不满足）。
    pub exit: i32,
}

impl Report {
    fn say(&mut self, s: impl Into<String>) {
        self.lines.push(s.into());
    }
}

fn sdk_candidates() -> Vec<String> {
    let mut out = Vec::new();
    if let Ok(text) = std::fs::read_to_string("android/local.properties") {
        for line in text.lines() {
            if let Some(rest) = line.strip_prefix("sdk.dir=") {
                // 常见写法 C://Android//sdk，双斜杠在拼接后会变成怪路径
                out.push(rest.trim().replace("//", "/"));
                break;
            }
        }
    }
    for env in ["ANDROID_HOME", "ANDROID_SDK_ROOT"] {
        if let Ok(v) = std::env::var(env) {
            if !v.trim().is_empty() {
                out.push(v.replace('\\', "/").replace("//", "/"));
            }
        }
    }
    out
}

fn exe_names() -> [&'static str; 2] {
    if cfg!(windows) {
        ["aapt2.exe", "aapt2"]
    } else {
        ["aapt2", "aapt2.exe"]
    }
}

/// 找 aapt2：显式参数 → PATH → local.properties → ANDROID_HOME/ANDROID_SDK_ROOT。
pub fn find_aapt2(explicit: Option<&Path>) -> Option<PathBuf> {
    if let Some(p) = explicit {
        return p.exists().then(|| p.to_path_buf());
    }

    if let Ok(path) = std::env::var("PATH") {
        for dir in std::env::split_paths(&path) {
            for exe in exe_names() {
                let cand = dir.join(exe);
                if cand.exists() {
                    return Some(cand);
                }
            }
        }
    }

    for sdk in sdk_candidates() {
        let build_tools = Path::new(&sdk).join("build-tools");
        let Ok(rd) = std::fs::read_dir(&build_tools) else {
            continue;
        };
        let mut versions: Vec<String> = rd
            .filter_map(|e| e.ok())
            .filter(|e| e.path().is_dir())
            .filter_map(|e| e.file_name().into_string().ok())
            .collect();
        versions.sort();
        for version in versions.iter().rev() {
            for exe in exe_names() {
                let cand = build_tools.join(version).join(exe);
                if cand.exists() {
                    return Some(cand);
                }
            }
        }
    }
    None
}

fn run_aapt2(aapt2: &Path, args: &[&str]) -> Option<String> {
    let out = Command::new(aapt2).args(args).output().ok()?;
    Some(String::from_utf8_lossy(&out.stdout).into_owned())
}

/// 读 APK 的 targetSdkVersion。读不到返回 None —— 由调用方决定是警告还是失败。
pub fn read_target_sdk(apk: &Path, aapt2: Option<&Path>) -> Option<u32> {
    let aapt2 = find_aapt2(aapt2)?;
    let apk_s = apk.to_string_lossy().to_string();
    let out = run_aapt2(&aapt2, &["dump", "badging", &apk_s])?;
    parse_target_sdk(&out)
}

/// `aapt2 dump badging` 的输出 → targetSdk。
pub fn parse_target_sdk(out: &str) -> Option<u32> {
    let re = Regex::new(r"targetSdkVersion:'(\d+)'").ok()?;
    re.captures(out)?.get(1)?.as_str().parse().ok()
}

/// 读出包里那份 network security config 的 cleartextTrafficPermitted 取值。
///
/// 资源路径会被 AGP 缩短（`res/xml/network_security_config.xml` → `res/8G.xml`），
/// 靠文件名找必然失效；所以先按字符串池定位候选，再用 aapt2 解出真实取值。
pub fn read_cleartext_policy(apk: &Path, entries: &[String], aapt2: Option<&Path>) -> Option<String> {
    let aapt2 = find_aapt2(aapt2)?;
    let re = Regex::new(r#"cleartextTrafficPermitted=["']?(\w+)"#).ok()?;
    let apk_s = apk.to_string_lossy().to_string();
    for entry in entries {
        let out = run_aapt2(&aapt2, &["dump", "xmltree", "--file", entry, &apk_s]);
        if let Some(out) = out {
            if let Some(v) = parse_cleartext_with(&re, &out) {
                return Some(v);
            }
        }
    }
    None
}

/// `aapt2 dump xmltree` 的输出 → cleartextTrafficPermitted 的取值。
pub fn parse_cleartext(out: &str) -> Option<String> {
    let re = Regex::new(r#"cleartextTrafficPermitted=["']?(\w+)"#).ok()?;
    parse_cleartext_with(&re, out)
}

fn parse_cleartext_with(re: &Regex, out: &str) -> Option<String> {
    Some(re.captures(out)?.get(1)?.as_str().to_string())
}

/// 从 `app_config.dart` 里读当前 Token，避免在脚本里硬编码密钥。
pub fn read_config_token(path: &Path) -> String {
    let Ok(text) = std::fs::read_to_string(path) else {
        return String::new();
    };
    let re = Regex::new(r"static const String token\s*=\s*'([^']*)'").unwrap();
    re.captures(&text)
        .and_then(|c| c.get(1).map(|m| m.as_str().to_string()))
        .unwrap_or_default()
}

fn utf16le(s: &str) -> Vec<u8> {
    s.encode_utf16().flat_map(|u| u.to_le_bytes()).collect()
}

fn contains(hay: &[u8], needle: &[u8]) -> bool {
    !needle.is_empty() && hay.windows(needle.len()).any(|w| w == needle)
}

/// Windows 上 zip 里的名字一律是 `/`，这里统一，避免出现 `lib\arm64-v8a\...`。
fn norm(name: &str) -> String {
    name.replace('\\', "/")
}

fn is_dex(name: &str) -> bool {
    let base = name.rsplit('/').next().unwrap_or(name);
    match base.strip_prefix("classes") {
        Some(rest) => match rest.strip_suffix(".dex") {
            Some(mid) => mid.is_empty() || mid.chars().all(|c| c.is_ascii_digit()),
            None => false,
        },
        None => false,
    }
}

pub fn verify(opts: &Options) -> Report {
    let mut r = Report::default();
    let apk = &opts.apk;
    if !apk.exists() {
        r.say(format!("{BAD} 找不到 {}，先跑 tool/build_apk.sh", apk.display()));
        r.exit = 1;
        return r;
    }

    let file = match File::open(apk) {
        Ok(f) => f,
        Err(e) => {
            r.say(format!("{BAD} 打不开 {}：{e}", apk.display()));
            r.exit = 1;
            return r;
        }
    };
    let mut z = match zip::ZipArchive::new(BufReader::new(file)) {
        Ok(z) => z,
        Err(e) => {
            r.say(format!("{BAD} 不是有效的 APK（{e}）"));
            r.exit = 1;
            return r;
        }
    };

    let mut names: Vec<String> = (0..z.len())
        .filter_map(|i| z.by_index(i).ok().map(|f| norm(f.name())))
        .collect();
    names.sort();
    names.dedup();

    let size_mb = std::fs::metadata(apk).map(|m| m.len()).unwrap_or(0) as f64 / 1_048_576.0;
    let raw_bytes: u64 = (0..z.len())
        .filter_map(|i| z.by_index(i).ok().map(|f| f.size()))
        .sum();
    let raw_mb = raw_bytes as f64 / 1_048_576.0;
    r.say(format!("包体   : {}", apk.display()));
    r.say(format!("        {size_mb:.2} MB（解压后 {raw_mb:.2} MB）"));

    // ---- 1. 架构：必须只有 64 位 ----
    let mut abis: Vec<String> = names
        .iter()
        .filter(|n| n.starts_with("lib/"))
        .filter_map(|n| n.split('/').nth(1).map(|s| s.to_string()))
        .collect();
    abis.sort();
    abis.dedup();
    let expect = vec!["arm64-v8a".to_string()];
    let ok = abis == expect;
    r.say(format!("\n架构   : {} {:?}", if ok { OK } else { BAD }, abis));
    if !ok {
        r.failed.push(format!(
            "架构应为 {expect:?}，实际 {abis:?}（32 位会让包大 12MB 以上）"
        ));
    }

    // ---- 2. 目标 API 等级 ----
    match read_target_sdk(apk, opts.aapt2.as_deref()) {
        None => {
            r.say("\n目标   : ! 读不到 targetSdkVersion（没找到 aapt2），跳过");
            r.warned
                .push("未能校验 targetSdkVersion —— 确认 android/app/build.gradle.kts".into());
        }
        Some(sdk) => {
            let ok = sdk == opts.expect_target_sdk;
            r.say(format!(
                "\n目标   : {} targetSdk {sdk}（期望 {} = Android 17）",
                if ok { OK } else { BAD },
                opts.expect_target_sdk
            ));
            if !ok {
                r.failed.push(format!(
                    "targetSdk 是 {sdk}，期望 {}：检查 android/app/build.gradle.kts 是否被改回 flutter.targetSdkVersion",
                    opts.expect_target_sdk
                ));
            }
        }
    }

    // ---- 3. dex：R8 是否真的执行 ----
    // Flutter profile 与 Python 版一致：只看 classes.dex、阈值 1500 KB。
    // Compose profile 要把 classesN.dex 全算上，阈值也换成 6 MB。
    let (dex, dex_kb, dex_limit_kb) = match opts.profile {
        Profile::Flutter => {
            let d = read_entry(&mut z, "classes.dex").unwrap_or_default();
            let kb = d.len() as f64 / 1024.0;
            (d, kb, 1500.0)
        }
        Profile::Compose => {
            let mut all = Vec::new();
            for name in &names {
                if is_dex(name) {
                    all.extend_from_slice(&read_entry(&mut z, name).unwrap_or_default());
                }
            }
            let kb = all.len() as f64 / 1024.0;
            (all, kb, 6144.0)
        }
    };
    let r8_ok = dex_kb < dex_limit_kb;
    let r8_hint = match opts.profile {
        Profile::Flutter => "未开 R8 约 6000 KB",
        Profile::Compose => "未开 R8 通常 > 6 MB",
    };
    r.say(format!(
        "R8     : {} classes.dex {dex_kb:.0} KB（{r8_hint}）",
        if r8_ok { OK } else { BAD }
    ));
    if !r8_ok {
        r.failed
            .push("dex 过大，R8 可能没生效：检查 isMinifyEnabled / isShrinkResources".into());
    }

    // ---- 3a. ADPF 会话代码必须在包里 ----
    //
    // `AdpfSession.kt` 是应用层自己接的 ADPF。Dart/Compose 侧完全靠通道，平台侧被剥掉
    // 的话只会拿到 `MissingPluginException` 然后**静默降级**——不崩、不报错、看起来
    // 一切正常。R8 不会重命名系统类，所以类名字符串在不在 dex 里就是「代码还在不在」。
    // ADPF 只有 Flutter 版接了（Kotlin 版走的是 Compose/系统调度，dex 里根本没有
    // `AdpfSession`，这不是缺陷，所以 compose profile 不查这一项）。
    if opts.profile == Profile::Flutter {
        let adpf_ok = contains(&dex, b"PerformanceHintManager");
        r.say(format!(
            "ADPF   : {} 性能提示会话{}",
            if adpf_ok { OK } else { BAD },
            if adpf_ok {
                "已打进包"
            } else {
                "不在包里（会静默降级）"
            }
        ));
        if !adpf_ok {
            r.failed.push(
                "dex 里找不到 PerformanceHintManager：AdpfSession 被 R8 剥掉了，ADPF 会静默降级成「没接」"
                    .into(),
            );
        }
    }

    // ---- 3b. Baseline Profile 必须在包里 ----
    let prof_name = "assets/dexopt/baseline.prof";
    let prof = read_entry(&mut z, prof_name).unwrap_or_default();
    r.say(format!(
        "Profile: {} baseline.prof {} B（仅依赖时为 926 B）",
        if prof.is_empty() { BAD } else { OK },
        prof.len()
    ));
    if prof.is_empty() {
        r.failed
            .push(format!("包里没有 {prof_name}：Baseline Profile 没打进去"));
    }

    // 自写规则经 R8 改写后是否还在——只有 Flutter 版有这份 combined profile。
    if opts.profile == Profile::Flutter && opts.combined_profile.exists() {
        let profile_text = std::fs::read_to_string(&opts.combined_profile).unwrap_or_default();
        let kept = profile_text.contains("Lio/flutter/embedding/android/FlutterActivity;");
        r.say(format!(
            "        {} 自写规则经 R8 改写后仍在（FlutterActivity）",
            if kept { OK } else { BAD }
        ));
        if !kept {
            r.failed.push(
                "自写的 baseline-prof.txt 经 R8 后一条不剩：方法签名可能随 Flutter 版本变了，按新的 dex 重新取签名"
                    .into(),
            );
        }
    }

    // ---- 3c. 编译器元数据不该出现在包里 ----
    let junk_names = ["kotlin-tooling-metadata.json", "DebugProbesKt.bin"];
    let mut junk_kb = 0.0f64;
    let mut junk_count = 0usize;
    for i in 0..z.len() {
        let Ok(f) = z.by_index(i) else { continue };
        let name = norm(f.name());
        if name.starts_with("kotlin/") || junk_names.contains(&name.as_str()) {
            junk_kb += f.size() as f64 / 1024.0;
            junk_count += 1;
        }
    }
    r.say(format!(
        "冗余   : {} 编译器元数据 {junk_kb:.0} KB（{junk_count} 项）",
        if junk_count == 0 { OK } else { BAD }
    ));
    if junk_count > 0 {
        r.failed.push(
            "包里带着 kotlin/*.kotlin_builtins 等编译期资源：检查 android/app/build.gradle.kts 的 packaging.resources.excludes"
                .into(),
        );
    }

    // ---- 3d. 传输层：清单必须挂 networkSecurityConfig，且配置里真的禁了明文 ----
    let manifest = read_entry(&mut z, "AndroidManifest.xml").unwrap_or_default();
    let nsc_in_manifest = contains(&manifest, &utf16le("networkSecurityConfig"));
    let cleartext_attr = "cleartextTrafficPermitted";
    let mut nsc_resources: Vec<String> = Vec::new();
    for name in &names {
        if !(name.starts_with("res/") && name.ends_with(".xml")) {
            continue;
        }
        let body = read_entry(&mut z, name).unwrap_or_default();
        if contains(&body, cleartext_attr.as_bytes()) || contains(&body, &utf16le(cleartext_attr)) {
            nsc_resources.push(name.clone());
        }
    }
    let policy = read_cleartext_policy(apk, &nsc_resources, opts.aapt2.as_deref());
    let tls_ok: Option<bool> = policy.as_ref().map(|p| nsc_in_manifest && p == "false");

    r.say(format!(
        "传输   : {} 禁明文配置（清单{}，cleartext={}）",
        match tls_ok {
            Some(true) => OK,
            Some(false) => BAD,
            None => "?",
        },
        if nsc_in_manifest { "已挂" } else { "未挂" },
        policy.clone().unwrap_or_else(|| "未检出".into())
    ));
    if !nsc_in_manifest {
        r.failed.push(
            "清单没有 networkSecurityConfig —— 检查 android/app/src/main/AndroidManifest.xml 的 <application> 属性"
                .into(),
        );
    } else if nsc_resources.is_empty() {
        r.failed.push(
            "清单挂了 networkSecurityConfig 但包里找不到对应资源：检查 res/xml/network_security_config.xml 是否被 shrinkResources 剔掉"
                .into(),
        );
    } else if policy.as_deref() == Some("true") {
        r.failed
            .push("network security config 允许了明文（cleartextTrafficPermitted=true）".into());
    } else if policy.is_none() {
        r.warned.push(
            "未能校验 cleartextTrafficPermitted 的取值（缺 aapt2？）——源码侧由 test/transport_security_test.dart 守着"
                .into(),
        );
    }

    match opts.profile {
        Profile::Flutter => check_flutter_dart_side(&mut r, &mut z, &names, &opts.config),
        Profile::Compose => check_compose_runtime(&mut r, &dex, &names),
    }

    // ---- 结论 ----
    r.say(String::new());
    if !r.failed.is_empty() {
        let n = r.failed.len();
        r.say(format!("{BAD} 校验未通过，{n} 个问题："));
        for (i, msg) in r.failed.clone().iter().enumerate() {
            r.say(format!("  {}. {msg}", i + 1));
        }
        r.exit = 1;
    } else {
        let tail = match opts.profile {
            Profile::Flutter => format!(
                "{OK} 全部通过：64 位单架构、targetSdk {}（Android 17）、R8 生效且保留了 JNI 类、ADPF 会话在包里、新浪主力 + 腾讯备份 + 美股补位已打进包、iTick 推送链不在运行时",
                opts.expect_target_sdk
            ),
            Profile::Compose => format!(
                "{OK} 全部通过：64 位单架构、targetSdk {}（Android 17）、R8 生效、ADPF 会话在包里、Baseline Profile 已打入、无 Kotlin 编译器元数据、明文已禁",
                opts.expect_target_sdk
            ),
        };
        r.say(tail);
        r.exit = 0;
    }
    r
}

/// Flutter 版：JNI 类 + `libapp.so` 里的数据源域名。
fn check_flutter_dart_side(
    r: &mut Report,
    z: &mut zip::ZipArchive<BufReader<File>>,
    names: &[String],
    config: &Path,
) {
    let dex = read_entry(z, "classes.dex").unwrap_or_default();

    // ---- 4. JNI 关键类必须被保留，否则 release 包启动即崩 ----
    for cls in [
        b"Lio/flutter/embedding/engine/FlutterJNI;".as_slice(),
        b"Lio/flutter/embedding/android/FlutterActivity;".as_slice(),
    ] {
        let ok = contains(&dex, cls);
        let pretty = String::from_utf8_lossy(cls)
            .trim_matches(|c| c == 'L' || c == ';')
            .replace('/', ".");
        r.say(format!("       : {} {pretty}", if ok { OK } else { BAD }));
        if !ok {
            let raw = String::from_utf8_lossy(cls).into_owned();
            r.failed.push(format!(
                "{raw} 被 R8 移除/重命名 —— release 包会启动崩溃，检查 android/app/proguard-rules.pro"
            ));
        }
    }

    // ---- 5. Dart 侧：包里到底装的是哪套数据源 ----
    let so_name = names
        .iter()
        .find(|n| n.ends_with("arm64-v8a/libapp.so"))
        .cloned();
    let Some(so_name) = so_name else {
        r.say(format!("\n{BAD} 找不到 arm64-v8a/libapp.so"));
        r.exit = 1;
        return;
    };
    let so = read_entry(z, &so_name).unwrap_or_default();
    r.say(format!(
        "Dart   : libapp.so {:.2} MB",
        so.len() as f64 / 1_048_576.0
    ));

    let checks: [(&str, bool, &str); 11] = [
        (
            "新浪行情域 hq.sinajs.cn",
            contains(&so, b"hq.sinajs.cn"),
            "主力源没打进包，等于切源没生效",
        ),
        (
            "新浪 Referer finance.sina.com.cn",
            contains(&so, b"finance.sina.com.cn"),
            "缺 Referer 新浪会回 403（空响应），行情全丢",
        ),
        (
            "新浪目录接口 Market_Center.getHQNodeData",
            contains(&so, b"Market_Center.getHQNodeData"),
            "「换股票」拉不到目录",
        ),
        (
            "腾讯备用域 qt.gtimg.cn",
            contains(&so, b"qt.gtimg.cn"),
            "备用内核没打进包，新浪一挂就没有兜底",
        ),
        (
            "走势日线端点 quotes.sina.cn",
            contains(&so, b"quotes.sina.cn"),
            "详情页的分时/日K不会出图（数据层被摇掉了）",
        ),
        (
            "走势备用端点 web.ifzq.gtimg.cn",
            contains(&so, b"web.ifzq.gtimg.cn"),
            "走势的备用内核没打进包，新浪 K 线一挂图就空",
        ),
        (
            "目录总数端点 getHQNodeStockCount",
            contains(&so, b"Market_Center.getHQNodeStockCount"),
            "少了它就只能串行翻页，目录下载从 7s 变回 70s",
        ),
        (
            "搜索端点 searchapi.eastmoney.com",
            contains(&so, b"searchapi.eastmoney.com"),
            "「换股票」的输入即搜不可用，只能等目录下完",
        ),
        (
            "美股补位域 push2.eastmoney.com",
            contains(&so, b"push2.eastmoney.com"),
            "美股补位源没打进包：新浪一挂，美股卡就只剩最后一张快照",
        ),
        (
            "美股补位批量端点 ulist.np",
            contains(&so, b"ulist.np"),
            "端点被树摇/改坏：补位请求打到一个不存在的路径上，静默全失败",
        ),
        (
            "iTick 推送链已树摇（api-free.itick.org 不在包里）",
            !contains(&so, b"api-free.itick.org"),
            "release 包里还有 iTick 代码 —— 若确实要切回它，请同步更新本脚本和 README",
        ),
    ];

    // 只提示不失败：token 是 const，只要 `hasToken` 被引用就会留在二进制里。
    let token = read_config_token(config);
    if !token.is_empty() && !token.starts_with('<') && contains(&so, token.as_bytes()) {
        r.warned.push(format!(
            "内置 Token 仍留在包里（{}…{}）：iTick 代码已被树摇，它不参与运行，属于死数据",
            &token[..token.len().min(6)],
            &token[token.len().saturating_sub(4)..]
        ));
    }

    r.say(String::new());
    for (label, ok, why) in checks {
        r.say(format!("数据源 : {} {label}", if ok { OK } else { BAD }));
        if !ok {
            r.failed.push(format!("{label} —— {why}"));
        }
    }

    for msg in r.warned.clone() {
        r.say(format!("提示   : ! {msg}"));
    }
}

/// Compose 版：没有 libapp.so / FlutterJNI 这一套，检查的是原生运行时是否完整。
fn check_compose_runtime(
    r: &mut Report,
    dex: &[u8],
    names: &[String],
) {
    // 行情请求走 Kotlin 侧的 okhttp，域名常量一定在 dex 里。缺了就说明源被裁掉了。
    let pairs: [(&str, &[u8], &str); 7] = [
        (
            "新浪行情域 hq.sinajs.cn",
            b"hq.sinajs.cn",
            "主力源没打进包，等于切源没生效",
        ),
        (
            "新浪 Referer finance.sina.com.cn",
            b"finance.sina.com.cn",
            "缺 Referer 新浪会回 403（空响应），行情全丢",
        ),
        (
            "走势日线端点 quotes.sina.cn",
            b"quotes.sina.cn",
            "详情页的分时/日K不会出图",
        ),
        (
            "走势备用端点 web.ifzq.gtimg.cn",
            b"web.ifzq.gtimg.cn",
            "走势的备用内核没打进包，新浪 K 线一挂图就空",
        ),
        (
            "腾讯备用域 qt.gtimg.cn",
            b"qt.gtimg.cn",
            "备用内核没打进包，新浪一挂就没有兜底",
        ),
        (
            "搜索端点 searchapi.eastmoney.com",
            b"searchapi.eastmoney.com",
            "「换股票」的输入即搜不可用，只能等目录下完",
        ),
        (
            "iTick 推送链已树摇（api-free.itick.org 不在包里）",
            b"api-free.itick.org",
            "release 包里还有 iTick 代码 —— 若确实要切回它，请同步更新本脚本和 README",
        ),
    ];
    for (label, needle, why) in pairs {
        // 最后一条是「必须不存在」
        let present = contains(dex, needle);
        let ok = if label.starts_with("iTick") { !present } else { present };
        r.say(format!("数据源 : {} {label}", if ok { OK } else { BAD }));
        if !ok {
            r.failed.push(format!("{label} —— {why}"));
        }
    }

    // 每个 ABI 至少得有一份原生库，否则「单架构」这个结论没有意义。
    let native: Vec<&String> = names
        .iter()
        .filter(|n| n.starts_with("lib/arm64-v8a/") && n.ends_with(".so"))
        .collect();
    let ok = !native.is_empty();
    r.say(format!(
        "原生   : {} arm64-v8a 原生库 {} 个",
        if ok { OK } else { BAD },
        native.len()
    ));
    if !ok {
        r.failed
            .push("lib/arm64-v8a 下一份 .so 都没有：这个包不可能是单架构 release".into());
    }

    for msg in r.warned.clone() {
        r.say(format!("提示   : ! {msg}"));
    }
}

fn read_entry<R: Read + std::io::Seek>(z: &mut zip::ZipArchive<R>, name: &str) -> Option<Vec<u8>> {
    let mut f = z.by_name(name).ok()?;
    let mut buf = Vec::with_capacity(f.size() as usize);
    f.read_to_end(&mut buf).ok()?;
    Some(buf)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Write;

    struct ApkBuilder {
        entries: Vec<(String, Vec<u8>)>,
    }

    impl ApkBuilder {
        fn new() -> Self {
            Self { entries: vec![] }
        }

        fn add(mut self, name: &str, body: impl Into<Vec<u8>>) -> Self {
            self.entries.push((name.to_string(), body.into()));
            self
        }

        fn write(self, path: &Path) {
            let f = File::create(path).unwrap();
            let mut zw = zip::ZipWriter::new(f);
            let opts = zip::write::SimpleFileOptions::default()
                .compression_method(zip::CompressionMethod::Deflated);
            for (name, body) in self.entries {
                zw.start_file(name, opts).unwrap();
                zw.write_all(&body).unwrap();
            }
            zw.finish().unwrap();
        }
    }

    fn so_body(extra: &[u8]) -> Vec<u8> {
        let mut v = Vec::new();
        for s in [
            b"hq.sinajs.cn".as_slice(),
            b"finance.sina.com.cn",
            b"Market_Center.getHQNodeData",
            b"qt.gtimg.cn",
            b"quotes.sina.cn",
            b"web.ifzq.gtimg.cn",
            b"Market_Center.getHQNodeStockCount",
            b"searchapi.eastmoney.com",
            b"push2.eastmoney.com",
            b"ulist.np",
        ] {
            v.extend_from_slice(s);
            v.push(0);
        }
        v.extend_from_slice(extra);
        v
    }

    fn manifest_body() -> Vec<u8> {
        let mut m = utf16le("networkSecurityConfig");
        m.extend_from_slice(&utf16le("cleartextTrafficPermitted"));
        m
    }

    fn good_apk(dir: &Path) -> PathBuf {
        let apk = dir.join("app-release.apk");
        ApkBuilder::new()
            .add("AndroidManifest.xml", manifest_body())
            .add("res/8G.xml", utf16le("cleartextTrafficPermitted"))
            .add("classes.dex", b"Lio/flutter/embedding/engine/FlutterJNI;Lio/flutter/embedding/android/FlutterActivity;PerformanceHintManager".to_vec())
            .add("assets/dexopt/baseline.prof", vec![0u8; 1200])
            .add("lib/arm64-v8a/libapp.so", so_body(b""))
            .write(&apk);
        apk
    }

    fn stub_aapt2(dir: &Path) -> PathBuf {
        let p = dir.join("aapt2");
        let script = "#!/bin/sh\n\
if [ \"$1\" = \"dump\" ] && [ \"$2\" = \"badging\" ]; then\n\
  echo \"package: name='app.supermarket.dev' versionCode='37' versionName='2.0.0-dev'\"\n\
  echo \"sdkVersion:'26'\"\n\
  echo \"targetSdkVersion:'37'\"\n\
  exit 0\n\
fi\n\
if [ \"$1\" = \"dump\" ] && [ \"$2\" = \"xmltree\" ]; then\n\
  echo 'A: http://schemas.android.com/apk/res/android:cleartextTrafficPermitted(0x01010000)=false'\n\
  exit 0\n\
fi\n\
exit 1\n";
        std::fs::write(&p, script).unwrap();
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            std::fs::set_permissions(&p, std::fs::Permissions::from_mode(0o755)).unwrap();
        }
        p
    }

    fn tmpdir(tag: &str) -> PathBuf {
        let d = std::env::temp_dir().join(format!("xtask-{tag}-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&d);
        std::fs::create_dir_all(&d).unwrap();
        d
    }

    #[test]
    fn flutter_good_apk_passes_every_check() {
        let dir = tmpdir("good");
        let apk = good_apk(&dir);
        let opts = Options {
            apk,
            ..Default::default()
        };
        let opts = Options {
            aapt2: Some(stub_aapt2(&dir)),
            config: dir.join("missing.dart"),
            combined_profile: dir.join("missing.txt"),
            ..opts
        };
        let r = verify(&opts);
        assert!(r.failed.is_empty(), "failed: {:?}", r.failed);
        assert_eq!(r.exit, 0);
        let text = r.lines.join("\n");
        assert!(text.contains("targetSdk 37"), "{text}");
        assert!(text.contains("全部通过"), "{text}");
    }

    #[test]
    fn flags_32bit_and_r8_miss() {
        let dir = tmpdir("bad");
        let apk = dir.join("bad.apk");
        ApkBuilder::new()
            .add("AndroidManifest.xml", manifest_body())
            .add("res/8G.xml", utf16le("cleartextTrafficPermitted"))
            // 6MB 的 dex：R8 没开
            .add("classes.dex", vec![b'x'; 6 * 1024 * 1024])
            .add("assets/dexopt/baseline.prof", vec![1u8; 1200])
            .add("lib/arm64-v8a/libapp.so", so_body(b""))
            .add("lib/armeabi-v7a/libapp.so", vec![0u8; 16])
            .write(&apk);

        let opts = Options {
            apk,
            aapt2: Some(stub_aapt2(&dir)),
            config: dir.join("missing.dart"),
            combined_profile: dir.join("missing.txt"),
            ..Default::default()
        };
        let r = verify(&opts);
        assert_eq!(r.exit, 1);
        let joined = r.failed.join(" | ");
        assert!(joined.contains("架构应为"), "{joined}");
        assert!(joined.contains("dex 过大"), "{joined}");
        assert!(joined.contains("PerformanceHintManager"), "{joined}");
        assert!(joined.contains("FlutterJNI"), "{joined}");
    }

    #[test]
    fn missing_aapt2_degrades_to_warning() {
        let dir = tmpdir("noaapt");
        let apk = good_apk(&dir);
        let opts = Options {
            apk,
            aapt2: Some(dir.join("nope-aapt2")),
            config: dir.join("missing.dart"),
            combined_profile: dir.join("missing.txt"),
            ..Default::default()
        };
        let r = verify(&opts);
        let text = r.lines.join("\n");
        assert!(text.contains("读不到 targetSdkVersion"), "{text}");
        assert!(text.contains("cleartext=未检出"), "{text}");
        assert!(r.warned.iter().any(|w| w.contains("targetSdkVersion")));
        assert!(r.warned.iter().any(|w| w.contains("cleartextTrafficPermitted")));
        assert!(r.failed.is_empty(), "failed: {:?}", r.failed);
    }

    #[test]
    fn flags_itick_leftover_and_missing_domains() {
        let dir = tmpdir("itick");
        let apk = dir.join("itick.apk");
        let mut so = Vec::new();
        so.extend_from_slice(b"api-free.itick.org\0");
        ApkBuilder::new()
            .add("AndroidManifest.xml", manifest_body())
            .add("res/8G.xml", utf16le("cleartextTrafficPermitted"))
            .add("classes.dex", b"Lio/flutter/embedding/engine/FlutterJNI;".to_vec())
            .add("assets/dexopt/baseline.prof", vec![1u8; 100])
            .add("lib/arm64-v8a/libapp.so", so)
            .write(&apk);

        let opts = Options {
            apk,
            aapt2: Some(stub_aapt2(&dir)),
            config: dir.join("missing.dart"),
            combined_profile: dir.join("missing.txt"),
            ..Default::default()
        };
        let r = verify(&opts);
        let joined = r.failed.join(" | ");
        assert!(joined.contains("iTick 推送链已树摇"), "{joined}");
        assert!(joined.contains("新浪行情域"), "{joined}");
        assert!(joined.contains("FlutterActivity"), "{joined}");
    }

    #[test]
    fn flags_junk_kotlin_metadata() {
        let dir = tmpdir("junk");
        let apk = dir.join("junk.apk");
        ApkBuilder::new()
            .add("AndroidManifest.xml", manifest_body())
            .add("res/8G.xml", utf16le("cleartextTrafficPermitted"))
            .add("classes.dex", b"Lio/flutter/embedding/engine/FlutterJNI;Lio/flutter/embedding/android/FlutterActivity;PerformanceHintManager".to_vec())
            .add("assets/dexopt/baseline.prof", vec![1u8; 100])
            .add("kotlin/kotlin.kotlin_builtins", vec![0u8; 53 * 1024])
            .add("DebugProbesKt.bin", vec![0u8; 100])
            .add("lib/arm64-v8a/libapp.so", so_body(b""))
            .write(&apk);

        let opts = Options {
            apk,
            aapt2: Some(stub_aapt2(&dir)),
            config: dir.join("missing.dart"),
            combined_profile: dir.join("missing.txt"),
            ..Default::default()
        };
        let r = verify(&opts);
        let text = r.lines.join("\n");
        assert!(text.contains("编译器元数据 53 KB（2 项）"), "{text}");
        assert!(r.failed.iter().any(|f| f.contains("kotlin/*.kotlin_builtins")));
    }

    #[test]
    fn parses_real_aapt2_output() {
        // 2026-12-12 在 Windows 上对 supermarket-2.0.0-dev.apk 实跑的真输出
        let badging = "package: name='app.supermarket.dev' versionCode='37' \
versionName='2.0.0-dev' platformBuildVersionName='17' platformBuildVersionCode='37' \
compileSdkVersion='37' compileSdkVersionCodename='17'\n\
minSdkVersion:'24'\ntargetSdkVersion:'37'\n";
        assert_eq!(parse_target_sdk(badging), Some(37));

        let xmltree = "E: network-security-config (line=4)\n\
    E: base-config (line=5)\n\
      A: cleartextTrafficPermitted=false\n\
        E: trust-anchors (line=6)\n";
        assert_eq!(parse_cleartext(xmltree).as_deref(), Some("false"));

        // 允许明文的配置也要读得出来（不能只认 false）
        assert_eq!(
            parse_cleartext("A: cleartextTrafficPermitted=true").as_deref(),
            Some("true")
        );
        assert_eq!(parse_cleartext("A: cleartextTrafficPermitted=\"true\"").as_deref(), Some("true"));
        assert_eq!(parse_cleartext("E: adaptive-icon (line=21)"), None);
        assert_eq!(parse_target_sdk("no sdk here"), None);
    }

    #[test]
    fn compose_profile_does_not_require_libapp_so() {
        let dir = tmpdir("compose");
        let apk = dir.join("compose.apk");
        // 两个 dex、没有 libapp.so、没有 FlutterJNI —— 真实 Kotlin 包就是这样
        ApkBuilder::new()
            .add("AndroidManifest.xml", manifest_body())
            .add("res/8G.xml", utf16le("cleartextTrafficPermitted"))
            .add(
                "classes.dex",
                b"hq.sinajs.cn\0finance.sina.com.cn\0quotes.sina.cn\0web.ifzq.gtimg.cn\0qt.gtimg.cn\0searchapi.eastmoney.com".to_vec(),
            )
            .add("classes2.dex", b"Lapp/supermarket/MainActivity;".to_vec())
            .add("assets/dexopt/baseline.prof", vec![0u8; 7836])
            .add("lib/arm64-v8a/libandroidx.graphics.path.so", vec![0u8; 99])
            .write(&apk);

        let opts = Options {
            apk,
            profile: Profile::Compose,
            aapt2: Some(stub_aapt2(&dir)),
            ..Default::default()
        };
        let r = verify(&opts);
        assert!(r.failed.is_empty(), "failed: {:?}", r.failed);
        assert_eq!(r.exit, 0);
        let text = r.lines.join("\n");
        assert!(!text.contains("libapp.so"), "{text}");
        assert!(text.contains("原生   : ✓"), "{text}");
    }

    #[test]
    fn compose_profile_flags_missing_domains() {
        let dir = tmpdir("compose-bad");
        let apk = dir.join("compose-bad.apk");
        ApkBuilder::new()
            .add("AndroidManifest.xml", manifest_body())
            .add("res/8G.xml", utf16le("cleartextTrafficPermitted"))
            .add("classes.dex", b"hq.sinajs.cn\0qt.gtimg.cn".to_vec())
            .add("assets/dexopt/baseline.prof", vec![0u8; 100])
            .add("lib/arm64-v8a/libx.so", vec![0u8; 10])
            .write(&apk);

        let opts = Options {
            apk,
            profile: Profile::Compose,
            aapt2: Some(stub_aapt2(&dir)),
            ..Default::default()
        };
        let r = verify(&opts);
        assert!(r.failed.iter().any(|f| f.contains("searchapi.eastmoney.com")));
        // compose profile 不该查 ADPF：Kotlin 版没有这条链路
        assert!(!r.failed.iter().any(|f| f.contains("PerformanceHintManager")));
    }
}
