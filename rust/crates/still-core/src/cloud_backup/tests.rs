//! Cloud backups against a stand-in for Signal that issues and checks real credentials, and
//! whose enclave keeps one token at a time, as the real one does.

use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::Mutex;

use async_trait::async_trait;
use base64::Engine as _;
use base64::engine::general_purpose::STANDARD as BASE64;
use http::{HeaderMap, Method, StatusCode};
use libsignal_account_keys::BackupKey;
use libsignal_core::Aci;
use libsignal_core::curve::PublicKey;
use libsignal_net::svrb::traits::{Backup, Prepare, Remove, Restore};
use libsignal_net::svrb::{self, BackupFileMetadataRef, BackupPreviousSecretDataRef};
use libsignal_svrb::{Backup4, Secret};
use serde_json::{Value, json};
use still_signal::cloud_backup::{
    BackupPreviousSecretData, BackupRestoreResponse, BackupStoreResponse, BackupUploadForm, Caller,
};
use still_signal::transport::HttpReply;
use still_store::chats::{ChatDao, MESSAGE_STATUS_DELIVERED, MessageRow, RecipientRow, ThreadRow};
use zkgroup::Timestamp;
use zkgroup::backups::{
    BackupAuthCredentialPresentation, BackupAuthCredentialRequest, BackupCredentialType,
    BackupLevel,
};
use zkgroup::generic_server_params::{
    GenericServerPublicParams, GenericServerSecretParams, GenericServerSecretParamsLegacy,
};

use super::*;

const DAY_MS: i64 = 24 * 60 * 60 * 1000;

struct FakeSignal {
    params: GenericServerSecretParams,
    state: Mutex<State>,
}

#[derive(Default)]
struct State {
    now_ms: i64,
    messages_id: Option<Vec<u8>>,
    media_id: Option<Vec<u8>>,
    public_keys: HashMap<[u8; 16], PublicKey>,
    archives: HashMap<[u8; 16], Bytes>,
    /// The enclave: the password that opens it, and what it holds.
    enclave: Option<(Vec<u8>, Secret)>,
    prepared: HashMap<Secret, Vec<u8>>,
    /// Whose upload form was handed out last.
    uploading: Option<[u8; 16]>,
    log: Vec<String>,
    fail_upload: bool,
    enclave_down: bool,
}

fn random() -> [u8; 32] {
    rand::Rng::random(&mut rand::rng())
}

fn reply(status: u16, body: Value) -> still_signal::Result<HttpReply> {
    Ok(HttpReply {
        status: StatusCode::from_u16(status).unwrap(),
        headers: HeaderMap::new(),
        body: Bytes::from(body.to_string()),
    })
}

impl FakeSignal {
    fn new(now_ms: i64) -> Self {
        Self {
            params: GenericServerSecretParamsLegacy::generate(random()).into(),
            state: Mutex::new(State {
                now_ms,
                ..Default::default()
            }),
        }
    }

    fn log(&self) -> Vec<String> {
        std::mem::take(&mut self.state.lock().unwrap().log)
    }

    /// Checks an anonymous request as Signal does and says whose backup it is about.
    fn authenticate(
        &self,
        state: &State,
        headers: &HeaderMap,
        new_key: Option<&PublicKey>,
    ) -> Option<[u8; 16]> {
        let bytes = |name: &str| BASE64.decode(headers.get(name)?.as_bytes()).ok();
        let presented = bytes("x-signal-zk-auth")?;
        let signature = bytes("x-signal-zk-auth-signature")?;
        let presentation: BackupAuthCredentialPresentation =
            zkgroup::deserialize(&presented).ok()?;
        let now = Timestamp::from_epoch_seconds(state.now_ms as u64 / 1000);
        presentation.verify(now, &self.params).ok()?;
        let id = presentation.backup_id().0;
        let key = new_key.or_else(|| state.public_keys.get(&id))?;
        key.verify_signature(&presented, &signature).then_some(id)
    }

    fn issue(&self, request: &[u8], from: u64, to: u64, kind: BackupCredentialType) -> Value {
        let request: BackupAuthCredentialRequest = zkgroup::deserialize(request).unwrap();
        (from..=to)
            .step_by(DAY_SECS as usize)
            .map(|day| {
                let time = Timestamp::from_epoch_seconds(day);
                let response = request.issue(time, BackupLevel::Free, kind, &self.params, random());
                json!({
                    "credential": BASE64.encode(zkgroup::serialize(&response)),
                    "redemptionTime": day,
                })
            })
            .collect()
    }
}

#[async_trait]
impl BackupServer for FakeSignal {
    fn public_params(&self) -> still_signal::Result<GenericServerPublicParams> {
        Ok(self.params.get_public_params())
    }

    async fn request(
        &self,
        caller: Caller,
        method: Method,
        path: &str,
        headers: HeaderMap,
        body: Option<Bytes>,
    ) -> still_signal::Result<HttpReply> {
        let mut state = self.state.lock().unwrap();
        let (route, query) = path.split_once('?').unwrap_or((path, ""));
        state.log.push(format!("{method} {route}"));
        let body: Value = body.map_or(Value::Null, |b| serde_json::from_slice(&b).unwrap());
        let decoded = |name: &str| body[name].as_str().map(|s| BASE64.decode(s).unwrap());
        if caller == Caller::Account {
            assert!(headers.get("x-signal-zk-auth").is_none(), "{path}");
            return match (method.as_str(), route) {
                ("PUT", "/v1/archives/backupid") => {
                    if let Some(id) = decoded("messagesBackupAuthCredentialRequest") {
                        state.messages_id = Some(id);
                    }
                    if let Some(id) = decoded("mediaBackupAuthCredentialRequest") {
                        state.media_id = Some(id);
                    }
                    reply(204, Value::Null)
                }
                ("GET", "/v1/archives/auth") => {
                    let (Some(messages), Some(media)) = (&state.messages_id, &state.media_id)
                    else {
                        return reply(404, Value::Null);
                    };
                    let seconds: Vec<u64> = query
                        .split('&')
                        .map(|p| p.split_once('=').unwrap().1.parse().unwrap())
                        .collect();
                    let [from, to] = seconds[..] else {
                        panic!("{query}")
                    };
                    assert_eq!((from % DAY_SECS, to % DAY_SECS), (0, 0));
                    assert!(to - from < 7 * DAY_SECS);
                    reply(
                        200,
                        json!({"credentials": {
                            "messages": self.issue(messages, from, to, BackupCredentialType::Messages),
                            "media": self.issue(media, from, to, BackupCredentialType::Media),
                        }}),
                    )
                }
                other => panic!("not a request of an account: {other:?}"),
            };
        }
        let new_key = (route == "/v1/archives/keys")
            .then(|| PublicKey::deserialize(&decoded("backupIdPublicKey").unwrap()).unwrap());
        let Some(id) = self.authenticate(&state, &headers, new_key.as_ref()) else {
            return reply(401, Value::Null);
        };
        match (method.as_str(), route) {
            ("PUT", "/v1/archives/keys") => {
                state.public_keys.insert(id, new_key.unwrap());
                reply(204, Value::Null)
            }
            ("GET", "/v1/archives/auth/svrb") => {
                reply(200, json!({"username": "u", "password": "p"}))
            }
            ("GET", "/v1/archives") => reply(
                200,
                json!({"cdn": 3, "backupDir": hex::encode(id), "mediaDir": "m",
                       "backupName": "messageBackup", "usedSpace": 0}),
            ),
            ("GET", "/v1/archives/auth/read") => {
                assert_eq!(query, "cdn=3");
                reply(200, json!({"headers": {"Authorization": "Basic x"}}))
            }
            ("GET", "/v1/archives/upload/form") => {
                state.uploading = Some(id);
                reply(
                    200,
                    json!({"cdn": 3, "key": "k", "headers": {"Upload-Metadata": "filename x"},
                           "signedUploadLocation": "https://cdn3.signal.org/upload/backups"}),
                )
            }
            ("POST", "/v1/archives") => reply(204, Value::Null),
            ("DELETE", "/v1/archives") => {
                state.archives.remove(&id);
                state.public_keys.remove(&id);
                reply(204, Value::Null)
            }
            other => panic!("not an anonymous request: {other:?}"),
        }
    }

    async fn upload(&self, form: &BackupUploadForm, archive: Bytes) -> still_signal::Result<()> {
        assert_eq!(form.cdn, 3);
        assert_eq!(form.headers["Upload-Metadata"], "filename x");
        let mut state = self.state.lock().unwrap();
        state.log.push("upload".into());
        if state.fail_upload {
            return Err(SignalError::Transport("connection lost".into()));
        }
        let id = state.uploading.take().expect("a form comes first");
        state.archives.insert(id, archive);
        Ok(())
    }

    async fn download(
        &self,
        cdn: u32,
        path: &str,
        headers: HeaderMap,
    ) -> still_signal::Result<HttpReply> {
        assert_eq!(cdn, 3);
        assert_eq!(headers["authorization"], "Basic x");
        let mut state = self.state.lock().unwrap();
        let whole = headers.get("range").is_none();
        state
            .log
            .push(if whole { "download" } else { "read start" }.into());
        let id = path
            .strip_prefix("/backups/")
            .and_then(|p| p.strip_suffix("/messageBackup"))
            .and_then(|dir| hex::decode(dir).ok())
            .expect("the path Signal gave");
        let Some(archive) = state.archives.get(id.as_slice()) else {
            return reply(404, Value::Null);
        };
        Ok(HttpReply {
            status: if whole {
                StatusCode::OK
            } else {
                StatusCode::PARTIAL_CONTENT
            },
            headers: HeaderMap::new(),
            body: archive.clone(),
        })
    }

    fn first_secret(&self, key: &BackupKey) -> BackupPreviousSecretData {
        self.state.lock().unwrap().log.push("first secret".into());
        svrb::create_new_backup_chain(&Enclave(self), key)
    }

    async fn store_token(
        &self,
        _auth: &SvrAuth,
        key: &BackupKey,
        secret: &[u8],
    ) -> std::result::Result<BackupStoreResponse, TokenError> {
        let previous: &[Enclave<'_>] = &[];
        svrb::store_backup(
            &[Enclave(self)],
            previous,
            key,
            BackupPreviousSecretDataRef(secret),
        )
        .await
    }

    async fn restore_token(
        &self,
        _auth: &SvrAuth,
        key: &BackupKey,
        metadata: &[u8],
    ) -> std::result::Result<BackupRestoreResponse, TokenError> {
        svrb::restore_backup(&[Enclave(self)], key, BackupFileMetadataRef(metadata)).await
    }
}

/// Holds the token of one password; the library does the rest as it does with the real one.
struct Enclave<'a>(&'a FakeSignal);

impl Prepare for Enclave<'_> {
    fn prepare(&self, password: &[u8]) -> Backup4 {
        let made = libsignal_net::env::PROD.svr_b.prepare(password);
        let mut state = self.0.state.lock().unwrap();
        state.prepared.insert(made.output, password.to_vec());
        made
    }
}

#[async_trait]
impl Backup for Enclave<'_> {
    async fn finalize(&self, backup: &Backup4) -> std::result::Result<(), TokenError> {
        let mut state = self.0.state.lock().unwrap();
        if state.enclave_down {
            return Err(TokenError::AllConnectionAttemptsFailed);
        }
        let password = state.prepared[&backup.output].clone();
        state.enclave = Some((password, backup.output));
        Ok(())
    }
}

#[async_trait]
impl Restore for Enclave<'_> {
    async fn restore(&self, password: &[u8]) -> std::result::Result<Secret, TokenError> {
        let state = self.0.state.lock().unwrap();
        if state.enclave_down {
            return Err(TokenError::AllConnectionAttemptsFailed);
        }
        match &state.enclave {
            Some((held, secret)) if held == password => Ok(*secret),
            Some(_) => Err(TokenError::RestoreFailed(3)),
            None => Err(TokenError::DataMissing),
        }
    }
}

#[async_trait]
impl Remove for Enclave<'_> {
    async fn remove(&self) -> std::result::Result<(), TokenError> {
        Ok(())
    }
}

/// An install of Sotto with an account and a conversation.
struct Install {
    store: StillStore,
    dir: PathBuf,
}

impl Drop for Install {
    fn drop(&mut self) {
        let _ = std::fs::remove_dir_all(&self.dir);
    }
}

fn now_ms() -> i64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .unwrap()
        .as_millis() as i64
}

impl Install {
    fn new(pool: &str, device_id: u32) -> Self {
        let dir = std::env::temp_dir().join(format!("sotto-cloud-{}", hex::encode(&random()[..8])));
        std::fs::create_dir_all(&dir).unwrap();
        let store = StillStore::open(dir.join("db"), &random()).unwrap();
        store
            .transaction(|conn| {
                let acct = AccountDao::new(conn);
                acct.put_str(
                    keys::ACI,
                    &Aci::from_uuid_bytes([0x51; 16]).service_id_string(),
                )?;
                acct.put_u32(keys::DEVICE_ID, device_id)?;
                acct.put_bytes(keys::PROFILE_KEY, &[0x11; 32])?;
                acct.put_bytes(keys::MEDIA_ROOT_BACKUP_KEY, &[0x22; 32])?;
                acct.put_str(keys::ACCOUNT_ENTROPY_POOL, pool)?;
                let dao = ChatDao::new(conn);
                let alice = dao.insert_recipient(&RecipientRow {
                    id: 0,
                    aci: Some(Aci::from_uuid_bytes([0x52; 16]).service_id_string()),
                    pni: None,
                    e164: Some("+15550000002".into()),
                    name: Some("Alice".into()),
                    profile_key: None,
                    profile_name: None,
                    profile_fetched_at: 0,
                    expire_timer_version: 1,
                })?;
                dao.insert_thread(&ThreadRow {
                    id: 0,
                    recipient_id: Some(alice),
                    group_id: None,
                    group_master_key: None,
                    title: None,
                    last_message_at: 0,
                    snippet: None,
                    unread: 0,
                    expire_timer: 0,
                    group_revision: -1,
                    can_edit: false,
                    muted: false,
                    pinned: false,
                    blocked: false,
                    archived: false,
                })?;
                Ok(())
            })
            .unwrap();
        Self { store, dir }
    }

    /// A message from Alice, which disappears `expires_in` seconds after `started`.
    fn message(&self, body: &str, expires_in: i32, started: Option<i64>) {
        let at = now_ms() - 60_000;
        self.store
            .with_conn(|conn| {
                let dao = ChatDao::new(conn);
                let count = dao.all_messages_chronological()?.len() as i64;
                dao.insert_message(&MessageRow {
                    id: 0,
                    thread_id: 1,
                    sender_id: Some(1),
                    sent_at: at + count,
                    received_at: at + count,
                    body: Some(body.into()),
                    attachment_count: 0,
                    status: MESSAGE_STATUS_DELIVERED,
                    expires_in,
                    expire_started_at: started,
                    unread: false,
                    quote_text: None,
                    quote_author_id: None,
                    edited: false,
                    quote_sent_at: None,
                    kind: still_store::chats::MESSAGE_KIND_NORMAL,
                    revision_at: None,
                })
            })
            .unwrap();
    }

    fn bodies(&self) -> Vec<String> {
        self.store
            .with_conn(|conn| ChatDao::new(conn).all_messages_chronological())
            .unwrap()
            .into_iter()
            .filter_map(|m| m.body)
            .collect()
    }

    fn cloud<'a>(&'a self, server: &'a FakeSignal) -> CloudBackup<'a, FakeSignal> {
        CloudBackup {
            store: &self.store,
            server,
            now_ms: server.state.lock().unwrap().now_ms,
        }
    }

    async fn write(&self, server: &FakeSignal) -> Result<CloudWritten> {
        self.cloud(server).write(&self.dir).await
    }

    async fn read(&self, server: &FakeSignal) -> Result<usize> {
        self.cloud(server)
            .read(&Labels::default(), &mut |_| {})
            .await
    }
}

fn recovery_key() -> String {
    AccountEntropyPool::generate(&mut rand::rng()).to_string()
}

#[tokio::test]
async fn a_backup_is_written_and_read_on_another_install() {
    let server = FakeSignal::new(now_ms());
    let pool = recovery_key();
    let old = Install::new(&pool, 1);
    old.message("Hello", 0, None);
    old.message("See you", 0, None);
    let first = old.write(&server).await.unwrap();
    assert_eq!(first.messages, 2);
    // Set up once, in this order; the enclave comes before the upload.
    assert_eq!(
        server.log(),
        [
            "GET /v1/archives/auth",
            "PUT /v1/archives/backupid",
            "GET /v1/archives/auth",
            "PUT /v1/archives/keys",
            "GET /v1/archives/auth/svrb",
            "GET /v1/archives",
            "GET /v1/archives/auth/read",
            "read start",
            "first secret",
            "GET /v1/archives/upload/form",
            "upload",
        ]
    );
    let state = cloud_state(&old.store).unwrap();
    assert!(state.available && state.at > 0);
    assert_eq!(state.bytes as u64, first.bytes);

    // The next one takes three requests, and only it can be read afterwards.
    old.message("Third", 0, None);
    assert_eq!(old.write(&server).await.unwrap().messages, 3);
    assert_eq!(
        server.log(),
        [
            "GET /v1/archives/auth/svrb",
            "GET /v1/archives/upload/form",
            "upload"
        ]
    );
    let new = Install::new(&pool, 1);
    assert_eq!(new.read(&server).await.unwrap(), 3);
    assert_eq!(new.bodies(), ["Hello", "See you", "Third"]);
    // Again adds nothing, and the restored install goes on from there.
    assert_eq!(new.read(&server).await.unwrap(), 0);
    new.message("Fourth", 0, None);
    assert_eq!(new.write(&server).await.unwrap().messages, 4);
    let third = Install::new(&pool, 1);
    assert_eq!(third.read(&server).await.unwrap(), 4);
}

#[tokio::test]
async fn an_upload_that_fails_leaves_the_backup_before_it_readable() {
    let server = FakeSignal::new(now_ms());
    let pool = recovery_key();
    let main = Install::new(&pool, 1);
    main.message("Hello", 0, None);
    main.write(&server).await.unwrap();
    main.message("More", 0, None);
    server.state.lock().unwrap().fail_upload = true;
    for _ in 0..3 {
        assert!(matches!(
            main.write(&server).await,
            Err(CloudProblem::Offline(_))
        ));
        let other = Install::new(&pool, 1);
        assert_eq!(other.read(&server).await.unwrap(), 1);
    }
    server.state.lock().unwrap().fail_upload = false;
    main.write(&server).await.unwrap();
    let other = Install::new(&pool, 1);
    assert_eq!(other.read(&server).await.unwrap(), 2);
}

#[tokio::test]
async fn a_backup_of_another_device_is_carried_on() {
    let server = FakeSignal::new(now_ms());
    let pool = recovery_key();
    let phone = Install::new(&pool, 1);
    phone.message("From the phone", 0, None);
    phone.write(&server).await.unwrap();
    server.log();
    // Sotto becomes the main device. While the enclave cannot be asked, nothing is started anew.
    let sotto = Install::new(&pool, 1);
    sotto.message("From Sotto", 0, None);
    server.state.lock().unwrap().enclave_down = true;
    assert!(matches!(
        sotto.write(&server).await,
        Err(CloudProblem::Offline(_))
    ));
    server.state.lock().unwrap().enclave_down = false;
    // An upload that fails now must not cost the phone's backup either.
    server.state.lock().unwrap().fail_upload = true;
    assert!(sotto.write(&server).await.is_err());
    server.state.lock().unwrap().fail_upload = false;
    assert_eq!(
        Install::new(&pool, 1).read(&server).await.unwrap(),
        1,
        "the phone's backup"
    );
    sotto.write(&server).await.unwrap();
    let log = server.log();
    assert!(!log.contains(&"first secret".to_owned()));
    assert!(!log.contains(&"PUT /v1/archives/backupid".to_owned()));
    let other = Install::new(&pool, 1);
    other.read(&server).await.unwrap();
    assert_eq!(other.bodies(), ["From Sotto"]);
}

#[tokio::test]
async fn another_recovery_key_starts_anew_and_leaves_the_media_id_alone() {
    let server = FakeSignal::new(now_ms());
    let first = Install::new(&recovery_key(), 1);
    first.message("Old key", 0, None);
    first.write(&server).await.unwrap();
    let media = server.state.lock().unwrap().media_id.clone();
    let messages = server.state.lock().unwrap().messages_id.clone();
    // The account gets another key, with everything kept for the old one still there.
    first
        .store
        .with_conn(|conn| {
            let acct = AccountDao::new(conn);
            acct.put_str(keys::ACCOUNT_ENTROPY_POOL, &recovery_key())?;
            acct.put_bytes(keys::MEDIA_ROOT_BACKUP_KEY, &[0x33; 32])
        })
        .unwrap();
    server.log();
    first.write(&server).await.unwrap();
    assert!(server.log().contains(&"first secret".to_owned()));
    let state = server.state.lock().unwrap();
    assert_ne!(state.messages_id, messages);
    assert_eq!(state.media_id, media);
    assert_eq!(state.archives.len(), 2);
}

#[tokio::test]
async fn credentials_last_a_week_and_a_refused_one_is_replaced() {
    let server = FakeSignal::new(now_ms());
    let main = Install::new(&recovery_key(), 1);
    main.message("Hello", 0, None);
    main.write(&server).await.unwrap();
    server.log();
    let pass = |days: i64| server.state.lock().unwrap().now_ms += days * DAY_MS;
    pass(6);
    assert!(
        !refresh_due(&main.store, main.cloud(&server).now_ms).unwrap(),
        "six days are not a week"
    );
    main.cloud(&server).refresh().await.unwrap();
    assert_eq!(server.log(), ["POST /v1/archives"]);
    pass(8);
    assert!(refresh_due(&main.store, main.cloud(&server).now_ms).unwrap());
    main.cloud(&server).refresh().await.unwrap();
    assert_eq!(server.log(), ["GET /v1/archives/auth", "POST /v1/archives"]);
    assert!(!refresh_due(&main.store, main.cloud(&server).now_ms).unwrap());
    // Signal has forgotten the key, as after a deletion elsewhere.
    server.state.lock().unwrap().public_keys.clear();
    main.cloud(&server).refresh().await.unwrap();
    assert_eq!(
        server.log(),
        [
            "POST /v1/archives",
            "GET /v1/archives/auth",
            "PUT /v1/archives/keys",
            "POST /v1/archives"
        ]
    );
}

#[tokio::test]
async fn deleting_leaves_nothing_and_a_new_backup_can_follow() {
    let server = FakeSignal::new(now_ms());
    let pool = recovery_key();
    let main = Install::new(&pool, 1);
    main.message("Hello", 0, None);
    main.write(&server).await.unwrap();
    main.cloud(&server).delete().await.unwrap();
    assert!(server.state.lock().unwrap().archives.is_empty());
    let state = cloud_state(&main.store).unwrap();
    assert_eq!((state.at, state.bytes), (0, 0));
    assert!(!refresh_due(&main.store, now_ms() + 90 * DAY_MS).unwrap());
    assert!(matches!(
        main.read(&server).await,
        Err(CloudProblem::NoBackup)
    ));
    main.write(&server).await.unwrap();
    assert_eq!(Install::new(&pool, 1).read(&server).await.unwrap(), 1);
}

#[tokio::test]
async fn messages_about_to_disappear_stay_out() {
    let server = FakeSignal::new(now_ms());
    let pool = recovery_key();
    let main = Install::new(&pool, 1);
    let hour = 3600;
    main.message("Stays", 0, None);
    main.message("A week, unread", 7 * 24 * hour, None);
    main.message("A week, since now", 7 * 24 * hour, Some(now_ms() - 30_000));
    main.message("An hour", hour, None);
    main.message(
        "Nearly over",
        7 * 24 * hour,
        Some(now_ms() - 6 * DAY_MS - DAY_MS / 2),
    );
    // Signal's validator, which `write` runs, refuses any of the last two.
    assert_eq!(main.write(&server).await.unwrap().messages, 3);
}

#[tokio::test]
async fn only_the_main_device_with_a_key_has_backups() {
    let server = FakeSignal::new(now_ms());
    let linked = Install::new(&recovery_key(), 2);
    assert!(matches!(
        linked.write(&server).await,
        Err(CloudProblem::NotMain)
    ));
    assert!(!cloud_state(&linked.store).unwrap().available);
    let keyless = Install::new(&recovery_key(), 1);
    keyless
        .store
        .with_conn(|conn| AccountDao::new(conn).remove(keys::ACCOUNT_ENTROPY_POOL))
        .unwrap();
    assert!(matches!(
        keyless.write(&server).await,
        Err(CloudProblem::NoKey)
    ));
    assert!(!cloud_state(&keyless.store).unwrap().available);
    assert!(server.log().is_empty());
}
