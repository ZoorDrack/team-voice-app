mod avatars;
mod banners;
mod session;
mod voice;

use jni::{
    objects::{JClass, JShortArray, JString},
    sys::{jboolean, jint, jlong, jstring},
    JNIEnv,
};
use serde_json::json;
use session::Session;
use std::{
    ptr,
    sync::{
        atomic::{AtomicI64, Ordering},
        Arc, Mutex,
    },
    time::Instant,
};
use tsclientlib::Identity;
use voice::{Frame, SAMPLES};

// Android owns one connection. A generation number keeps late audio callbacks from
// accessing a new connection, without passing native pointers to Java.
static CURRENT: Mutex<Option<(i64, Arc<Session>)>> = Mutex::new(None);
static NEXT: AtomicI64 = AtomicI64::new(1);

fn get(handle: i64) -> Option<Arc<Session>> {
    CURRENT
        .lock()
        .ok()?
        .as_ref()
        .filter(|s| s.0 == handle)
        .map(|s| s.1.clone())
}

fn java_string(env: &JNIEnv, value: String) -> jstring {
    env.new_string(value)
        .map(JString::into_raw)
        .unwrap_or(ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_dev_teamvoice_Bridge_identity(
    mut env: JNIEnv,
    _: JClass,
    key: JString,
) -> jstring {
    let Ok(key) = env.get_string(&key) else {
        return ptr::null_mut();
    };
    let key: String = key.into();
    let Ok(Some(info)) = std::panic::catch_unwind(|| {
        let id = if key.is_empty() {
            Identity::create()
        } else {
            Identity::new_from_str(&key).ok()?
        };
        Some(session::identity_info(&id))
    }) else {
        return ptr::null_mut();
    };
    java_string(&env, info.to_string())
}

#[no_mangle]
pub extern "system" fn Java_dev_teamvoice_Bridge_open(
    mut env: JNIEnv,
    _: JClass,
    login: JString,
) -> jlong {
    let Ok(login) = env.get_string(&login) else {
        return 0;
    };
    let Ok(login) = serde_json::from_str(&String::from(login)) else {
        return 0;
    };
    let mut slot = CURRENT.lock().unwrap();
    if slot.is_some() {
        return 0;
    }
    let id = NEXT.fetch_add(1, Ordering::Relaxed);
    *slot = Some((id, Session::start(login)));
    id
}

#[no_mangle]
pub extern "system" fn Java_dev_teamvoice_Bridge_close(_: JNIEnv, _: JClass, handle: jlong) {
    let mut slot = CURRENT.lock().unwrap();
    if let Some((id, session)) = slot.as_ref() {
        if *id == handle {
            session.stop.notify_one();
            *slot = None;
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_dev_teamvoice_Bridge_command(
    mut env: JNIEnv,
    _: JClass,
    handle: jlong,
    command: JString,
) -> jboolean {
    let Some(session) = get(handle) else { return 0 };
    let Ok(text) = env.get_string(&command) else {
        return 0;
    };
    let Ok(cmd) = serde_json::from_str(&String::from(text)) else {
        return 0;
    };
    session.commands.try_send(cmd).is_ok().into()
}

#[no_mangle]
pub extern "system" fn Java_dev_teamvoice_Bridge_poll(
    env: JNIEnv,
    _: JClass,
    handle: jlong,
) -> jstring {
    let Some(session) = get(handle) else {
        return ptr::null_mut();
    };
    let mut events = std::mem::take(&mut *session.events.lock().unwrap());
    let audio = session.audio.lock().unwrap_or_else(|e| e.into_inner());
    let speakers: Vec<_> = audio
        .get_queues()
        .iter()
        .map(|(id, q)| {
            if q.is_whispering() {
                -i32::from(*id)
            } else {
                i32::from(*id)
            }
        })
        .collect();
    drop(audio);
    events.push_back(json!({"type":"speakers", "ids":speakers}));
    java_string(&env, json!(events).to_string())
}

#[no_mangle]
pub extern "system" fn Java_dev_teamvoice_Bridge_capture(
    env: JNIEnv,
    _: JClass,
    handle: jlong,
    input: JShortArray,
    target: jint,
    context: jlong,
) {
    let Some(session) = get(handle) else { return };
    let mut frame = Frame {
        pcm: [0; SAMPLES],
        target,
        context: context as u64,
        captured: Instant::now(),
    };
    if target < 0
        || env
            .get_short_array_region(&input, 0, &mut frame.pcm)
            .is_ok()
    {
        let _ = session.frames.try_send(frame);
    }
}

#[no_mangle]
pub extern "system" fn Java_dev_teamvoice_Bridge_play(
    env: JNIEnv,
    _: JClass,
    handle: jlong,
    output: JShortArray,
) -> jboolean {
    let Some(session) = get(handle) else { return 0 };
    let mut samples = [0.0; SAMPLES * 2];
    if std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        session.audio.lock().unwrap().fill_buffer(&mut samples);
    }))
    .is_err()
    {
        return 0;
    }
    let pcm = samples.map(|v| (v * 32767.0) as i16);
    env.set_short_array_region(&output, 0, &pcm).is_ok().into()
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn identity_survives_reload_and_preserves_level() {
        let id = Identity::create();
        let info = session::identity_info(&id);
        let again = Identity::new_from_ts_str(info["key"].as_str().unwrap()).unwrap();
        assert_eq!(info, session::identity_info(&again));
    }
}

#[cfg(test)]
mod loopback;

#[no_mangle]
pub extern "system" fn Java_dev_teamvoice_Bridge_avatar(
    mut env: JNIEnv,
    _: JClass,
    handle: jlong,
    name: JString,
) -> jni::sys::jbyteArray {
    let Some(session) = get(handle) else {
        return ptr::null_mut();
    };
    let Ok(key) = env.get_string(&name) else {
        return ptr::null_mut();
    };
    let Some(bytes) = session.take_avatar(&String::from(key)) else {
        return ptr::null_mut();
    };
    env.byte_array_from_slice(&bytes)
        .map(|a| a.into_raw())
        .unwrap_or(ptr::null_mut())
}
