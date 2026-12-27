//! UniFFI bindings for YPtun's Rust subscription decoder & `yptun-enc://` decryptor.

use yptun_core::crypto;
use yptun_core::subscription;

/// Decrypted subscription text + whether any `yptun-enc://` line was present.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct SubDecrypted {
    pub text: String,
    pub encrypted: bool,
}

#[uniffi::export]
pub fn sub_to_link_text(body: String) -> String {
    subscription::to_link_text(&body)
}

#[uniffi::export]
pub fn sub_to_links(body: String) -> Vec<String> {
    subscription::to_links(&body)
}

#[uniffi::export]
pub fn sub_maybe_base64_decode(value: String) -> Option<String> {
    subscription::maybe_base64_decode(&value)
}

#[uniffi::export]
pub fn sub_decode_base64_chunk(value: String) -> Option<String> {
    subscription::decode_base64_chunk(&value)
}

#[uniffi::export]
pub fn sub_decrypt_lines(text: String) -> SubDecrypted {
    let res = crypto::decrypt_subscription_lines(&text);
    SubDecrypted {
        text: res.text,
        encrypted: res.encrypted,
    }
}

#[uniffi::export]
pub fn sub_decrypt_line(line: String) -> Option<String> {
    crypto::decrypt_subscription_line(&line)
}
