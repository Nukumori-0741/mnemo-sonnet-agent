// Mnemo Desktop 壳：拉起 Python sidecar（sea 核心）、托盘常驻、
// 关窗缩到托盘（定时 sleep 在 sidecar 里跑，常驻才生效）。
#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

use std::process::{Child, Command};
use std::sync::Mutex;
use tauri::menu::{Menu, MenuItem};
use tauri::tray::TrayIconBuilder;
use tauri::{Manager, WindowEvent};

struct Sidecar(Mutex<Option<Child>>);

fn spawn_sidecar(app: &tauri::AppHandle) -> Option<Child> {
    // 优先仓库内相对路径（开发），其次打包资源目录
    let mut candidates = vec![
        std::path::PathBuf::from("../sidecar/server.py"),
        std::path::PathBuf::from("desktop/sidecar/server.py"),
    ];
    if let Ok(res) = app.path().resource_dir() {
        candidates.push(res.join("sidecar/server.py"));
    }
    let script = candidates.into_iter().find(|p| p.exists())?;
    let python = if cfg!(windows) { "python" } else { "python3" };
    Command::new(python).arg(script).spawn().ok()
}

fn main() {
    tauri::Builder::default()
        .setup(|app| {
            let child = spawn_sidecar(app.handle());
            app.manage(Sidecar(Mutex::new(child)));

            let show = MenuItem::with_id(app, "show", "打开工作台", true, None::<&str>)?;
            let sleep = MenuItem::with_id(app, "sleep", "立即 Sleep 整理记忆", true, None::<&str>)?;
            let quit = MenuItem::with_id(app, "quit", "退出", true, None::<&str>)?;
            let menu = Menu::with_items(app, &[&show, &sleep, &quit])?;
            TrayIconBuilder::new()
                .menu(&menu)
                .tooltip("Mnemo Desktop")
                .on_menu_event(|app, event| match event.id.as_ref() {
                    "show" => {
                        if let Some(w) = app.get_webview_window("main") {
                            let _ = w.show();
                            let _ = w.set_focus();
                        }
                    }
                    "sleep" => {
                        // 调 sidecar 的 sleep 接口（curl 不依赖，起 python 一行）
                        let python = if cfg!(windows) { "python" } else { "python3" };
                        let _ = Command::new(python)
                            .args(["-c",
                                "import urllib.request;urllib.request.urlopen(urllib.request.Request('http://127.0.0.1:18765/api/memory/sleep',data=b'{}',headers={'Content-Type':'application/json'}))"])
                            .spawn();
                    }
                    "quit" => {
                        if let Some(state) = app.try_state::<Sidecar>() {
                            if let Ok(mut guard) = state.0.lock() {
                                if let Some(mut c) = guard.take() {
                                    let _ = c.kill();
                                }
                            }
                        }
                        app.exit(0);
                    }
                    _ => {}
                })
                .build(app)?;
            Ok(())
        })
        .on_window_event(|window, event| {
            if let WindowEvent::CloseRequested { api, .. } = event {
                // 关窗不退出：缩托盘，sidecar 继续跑定时 sleep
                api.prevent_close();
                let _ = window.hide();
            }
        })
        .run(tauri::generate_context!())
        .expect("error while running Mnemo Desktop");
}
