//! Finding a Signal account by phone number or by username, to start a conversation with
//! someone not yet among the contacts.

use std::time::Duration;

use base64::Engine as _;
use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use http::{HeaderMap, Method, StatusCode};
use libsignal_core::Aci;
use libsignal_net::auth::Auth;
use libsignal_net::chat::ChatConnection;
use serde::Deserialize;

use crate::transport::SignalTransport;
use crate::{Result, SignalError};

#[derive(Deserialize)]
struct DirectoryAuth {
    username: String,
    password: String,
}

/// Credentials for the contact discovery enclave, from the account's own connection.
pub async fn fetch_directory_auth(auth_ws: &ChatConnection) -> Result<Auth> {
    let reply = SignalTransport::ws_request(
        auth_ws,
        Method::GET,
        "/v2/directory/auth",
        HeaderMap::new(),
        None,
        Duration::from_secs(20),
    )
    .await?
    .ensure_success("/v2/directory/auth")?;
    let auth: DirectoryAuth = serde_json::from_slice(&reply.body)
        .map_err(|e| SignalError::Transport(format!("parse directory auth: {e}")))?;
    Ok(Auth {
        username: auth.username,
        password: auth.password,
    })
}

/// Why a username could not be looked up.
#[derive(Debug, PartialEq, Eq)]
pub enum UsernameLookup {
    Found(Aci),
    /// Nobody has this username.
    NotFound,
    /// Not a username Signal allows, such as one without a number after the dot.
    Invalid,
}

#[derive(Deserialize)]
struct AccountIdentifier {
    uuid: String,
}

/// The username's hash as Signal's server knows it, in URL-safe base64; only the hash is sent.
pub fn username_hash(username: &str) -> Option<String> {
    let parsed = usernames::Username::new(username.trim().trim_start_matches('@')).ok()?;
    Some(URL_SAFE_NO_PAD.encode(parsed.hash()))
}

/// Finds the account with a username such as `ada.42`. Signal answers this only on a connection
/// that does not name the asking account.
pub async fn lookup_username(unauth_ws: &ChatConnection, username: &str) -> Result<UsernameLookup> {
    let Some(hash) = username_hash(username) else {
        return Ok(UsernameLookup::Invalid);
    };
    let reply = SignalTransport::ws_request(
        unauth_ws,
        Method::GET,
        &format!("/v1/accounts/username_hash/{hash}"),
        HeaderMap::new(),
        None,
        Duration::from_secs(20),
    )
    .await?;
    if reply.status == StatusCode::NOT_FOUND {
        return Ok(UsernameLookup::NotFound);
    }
    let reply = reply.ensure_success("/v1/accounts/username_hash")?;
    let found: AccountIdentifier = serde_json::from_slice(&reply.body)
        .map_err(|e| SignalError::Transport(format!("parse username lookup: {e}")))?;
    Aci::parse_from_service_id_string(&found.uuid)
        .map(UsernameLookup::Found)
        .ok_or(SignalError::InvalidEnvelope(
            "username lookup returned no ACI",
        ))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn usernames_are_hashed_only_when_signal_allows_them() {
        let hash = username_hash("ada.42").expect("valid username");
        assert_eq!(URL_SAFE_NO_PAD.decode(&hash).unwrap().len(), 32);
        // Case and a leading "@" do not change which account is meant.
        assert_eq!(username_hash("@Ada.42"), Some(hash));
        assert_eq!(username_hash("ada"), None);
        assert_eq!(username_hash("1ada.42"), None);
        assert_eq!(username_hash("ada.4x"), None);
    }
}
