//! Unified, OS-agnostic Still engine facade.
//!
//! Owns the encrypted [`StillStore`], pinned [`SignalTransport`], Tokio runtime, background
//! receive/send/prekey/expiry/history tasks, and provides the complete query and command API
//! consumed by Android (`still-ffi` / BoltFFI) and future desktop/CLI frontends.

use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicI64, Ordering};
use std::sync::{Arc, Mutex as StdMutex, Weak};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use libsignal_net::chat::ChatConnection;
use libsignal_net::chat::server_requests::ServerEvent;
use libsignal_protocol::Fingerprint;
use prost::Message as _;
use still_signal::SignalError;
use still_signal::calling::{CallingHttpReply, TurnServerInfo, send_sfu_http_request};
use still_signal::cipher::{UndecryptableEnvelope, parse_aci};
use still_signal::env::{LIBRARIES_UPDATED, SFU_URL, endorsement_public_key_bytes};
use still_signal::proto::signalservice::{CallMessage, call_message};
use still_signal::transport::SignalTransport;
use still_store::account::{AccountDao, keys};
use still_store::call_links::CallLinkDao;
pub use still_store::call_links::CallLinkRow;
use still_store::chats::{
    AttachmentRow, ChatDao, Flag, MessageRow, PollRow, ThreadListRow, ThreadRow,
};
use still_store::{
    AccountKind, DB_KEY_LEN, StillStore, is_plaintext_sqlite, migrate_plaintext_to_encrypted,
};
use tokio::runtime::{Builder as RuntimeBuilder, Runtime};
use tokio::sync::{Mutex as AsyncMutex, Notify, watch};
use tokio::task::JoinHandle;
use zeroize::Zeroizing;

use crate::attachments::AttachmentManager;
use crate::calls::{
    CallHangupKind, CallIdentityKeys, GroupCallMemberCipher, GroupCallPeerInfo,
    OutgoingCallMessage, fetch_turn_servers, group_call_member_ciphers,
    group_call_peer_for_group_id, group_call_peer_for_thread, peer_call_keys,
    resolve_display_names, send_call_signaling,
};
use crate::directory::Directory;
use crate::formatting::{StyleSpan, TextStyle};
use crate::history;
use crate::labels::{Labels, SharedLabels};
use crate::linking;
use crate::platform::{
    ConnectionState, EventSink, IncomingCallSignaling, LinkState, NewMessage, PlatformPower,
};
use crate::prekeys::PreKeyManager;
use crate::processor::{EnvelopeProcessor, stored_snippet};
use crate::receive::ReceiveLoop;
use crate::registration;
use crate::sender::SendQueue;
use crate::{CoreError, Result};

mod group_admin;
pub use group_admin::{GroupInfo, GroupLinkInfo, GroupStanding, JoinResult};
mod profile;
pub use profile::{Profile, ProfileResult};
mod backup;
mod cloud_backup;
pub use backup::{BackupRead, BackupWrite};
pub use still_signal::groups::{JoinInfo, LinkAccess, LinkProblem};

/// Messages from one person. Until 0.9.0 the switch for all messages; see [`read_settings`].
const SETTING_NOTIFICATIONS: &str = "setting.notifications";
const SETTING_PREVIEW: &str = "setting.preview";
const SETTING_ENTER_SENDS: &str = "setting.enter_sends";
const SETTING_LARGE_TEXT: &str = "setting.large_text";
/// Until 0.9.0 the switch for groups, below the one for all messages. Only read.
const SETTING_GROUP_NOTIFICATIONS: &str = "setting.group_notifications";
const SETTING_GROUP_MESSAGES: &str = "setting.group_messages";
const SETTING_GROUP_PREVIEW: &str = "setting.group_preview";
/// Calls from one person. Until 0.9.0 the switch for all calls; see [`read_settings`].
const SETTING_CALL_NOTIFICATIONS: &str = "setting.call_notifications";
const SETTING_CALL_PREVIEW: &str = "setting.call_preview";
const SETTING_GROUP_CALLS: &str = "setting.group_calls";
const SETTING_GROUP_CALL_PREVIEW: &str = "setting.group_call_preview";

/// What a notification shows: the name and the message, only the name, or neither.
const PREVIEW_ALL: i32 = 0;
const PREVIEW_NAME: i32 = 1;
const PREVIEW_NOTHING: i32 = 2;

fn now_millis() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as i64)
        .unwrap_or(0)
}

// --- Domain view models shared across Android (BoltFFI) and desktop/CLI ---

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct AccountInfo {
    pub number: Option<String>,
    pub device_id: i32,
    pub aci: String,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct AppSettings {
    pub read_receipts: bool,
    pub typing_indicators: bool,
    /// Whether messages from one person notify. Groups and calls have switches of their own.
    pub notifications: bool,
    /// What such a notification shows: 0 = NameAndMessage, 1 = NameOnly, 2 = Nothing
    pub preview: i32,
    pub enter_sends: bool,
    pub large_text: bool,
    /// Whether messages in groups notify, and what is shown of them.
    pub group_notifications: bool,
    pub group_preview: i32,
    /// Whether calls from one person ring. Off, a call goes unanswered and is only reported as
    /// missed. A call has no message to show: 1 = NameOnly, 2 = Nothing
    pub call_notifications: bool,
    pub call_preview: i32,
    /// The same for calls in groups; off, the conversation still shows that a call is on.
    pub group_call_notifications: bool,
    pub group_call_preview: i32,
    /// Whether messages and calls from people neither among the contacts nor accepted are
    /// dropped unseen, instead of arriving as a message request.
    pub block_unknown: bool,
}

impl Default for AppSettings {
    fn default() -> Self {
        Self {
            read_receipts: true,
            typing_indicators: true,
            notifications: true,
            preview: PREVIEW_ALL,
            enter_sends: false,
            large_text: false,
            group_notifications: true,
            group_preview: PREVIEW_ALL,
            call_notifications: true,
            call_preview: PREVIEW_NAME,
            group_call_notifications: true,
            group_call_preview: PREVIEW_NAME,
            block_unknown: false,
        }
    }
}

/// Whether a new message in a conversation is announced with a notification.
fn notifies(settings: &AppSettings, muted: bool, is_group: bool) -> bool {
    !muted
        && if is_group {
            settings.group_notifications
        } else {
            settings.notifications
        }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ThreadSummary {
    pub id: i64,
    pub title: String,
    pub snippet: String,
    pub time: i64,
    pub unread: i32,
    pub is_group: bool,
    pub is_self: bool,
    pub expire_timer: i32,
    pub can_edit: bool,
    pub muted: bool,
    pub pinned: bool,
    pub blocked: bool,
    pub archived: bool,
    /// Someone unknown wrote first; nothing is sent to them until the request is answered.
    pub request: bool,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Contact {
    pub id: i64,
    pub name: String,
    pub number: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Member {
    pub id: i64,
    pub name: String,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum AttachmentKind {
    Photo,
    Voice,
    File,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ChatAttachment {
    pub id: i64,
    pub kind: AttachmentKind,
    pub path: Option<String>,
    pub name: String,
    pub size: i64,
    pub content_type: String,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ChatPollOption {
    pub text: String,
    pub votes: i32,
    /// Whether this account chose it.
    pub chosen: bool,
}

/// A poll; the question is the body of its message.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ChatPoll {
    pub allow_multiple: bool,
    pub ended: bool,
    pub options: Vec<ChatPollOption>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ChatMessage {
    pub id: i64,
    pub outgoing: bool,
    pub sender: Option<String>,
    pub body: String,
    pub sent_at: i64,
    /// 0=Sending, 1=Sent, 2=Delivered, 3=Read, 4=Failed
    pub status: i32,
    pub edited: bool,
    pub quote: Option<String>,
    pub reactions: Option<String>,
    pub attachments: Vec<ChatAttachment>,
    pub poll: Option<ChatPoll>,
    pub is_event: bool,
    /// Bold, italic, strikethrough, monospace and spoiler parts of `body`.
    pub styles: Vec<StyleSpan>,
    pub preview: Option<ChatLinkPreview>,
    pub contacts: Vec<ChatContact>,
    /// `Some(opened)` for a photo or video that can be viewed once.
    pub view_once: Option<bool>,
    /// Not yet read when the conversation was last listed.
    pub unread: bool,
    /// The quoted message, if it is in this conversation.
    pub quote_id: Option<i64>,
}

/// The preview of a link in a message.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ChatLinkPreview {
    pub url: String,
    pub title: Option<String>,
    pub description: Option<String>,
}

/// A contact card in a message. `contact_id` is set when Still knows someone with one of its
/// numbers on Signal.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ChatContact {
    pub name: String,
    pub numbers: Vec<String>,
    pub contact_id: Option<i64>,
}

/// Who reacted to a message, and with what.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ReactionInfo {
    pub name: String,
    pub emoji: String,
}

/// When one recipient got an outgoing message and read it.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ReceiptInfo {
    pub name: String,
    pub delivered_at: Option<i64>,
    pub read_at: Option<i64>,
}

/// What is known about a message beyond what its bubble shows.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct MessageInfo {
    pub outgoing: bool,
    pub sent_at: i64,
    pub received_at: i64,
    /// When it was last edited.
    pub edited_at: Option<i64>,
    /// 0=Sending, 1=Sent, 2=Delivered, 3=Read, 4=Failed
    pub status: i32,
    pub is_group: bool,
    /// For an outgoing message: everyone it was sent to.
    pub recipients: Vec<ReceiptInfo>,
}

/// Styles, previews, contacts and view-once marks of the messages of one thread.
#[derive(Default)]
struct Extras {
    styles: std::collections::HashMap<i64, Vec<StyleSpan>>,
    previews: std::collections::HashMap<i64, ChatLinkPreview>,
    contacts: std::collections::HashMap<i64, Vec<ChatContact>>,
    view_once: std::collections::HashMap<i64, bool>,
}

impl Extras {
    /// [`own`] is this account's number, whose country code a contact card's national numbers take.
    fn load(dao: &ChatDao<'_>, own: Option<&str>, thread_id: i64) -> still_store::Result<Self> {
        let mut extras = Self::default();
        for (id, start, length, style) in dao.body_styles_for_thread(thread_id)? {
            if let Some(style) = TextStyle::from_proto(style) {
                extras.styles.entry(id).or_default().push(StyleSpan {
                    start,
                    length,
                    style,
                });
            }
        }
        for p in dao.link_previews_for_thread(thread_id)? {
            extras.previews.insert(
                p.message_id,
                ChatLinkPreview {
                    url: p.url,
                    title: p.title,
                    description: p.description,
                },
            );
        }
        for c in dao.shared_contacts_for_thread(thread_id)? {
            let mut contact_id = None;
            for number in &c.numbers {
                let e164 = crate::numbers::normalize(number, own)
                    .unwrap_or_else(|| normalize_e164(number));
                contact_id = dao.recipient_id_by_e164(&e164)?;
                if contact_id.is_some() {
                    break;
                }
            }
            extras
                .contacts
                .entry(c.message_id)
                .or_default()
                .push(ChatContact {
                    name: c.name,
                    numbers: c.numbers,
                    contact_id,
                });
        }
        extras.view_once = dao.view_once_for_thread(thread_id)?.into_iter().collect();
        Ok(extras)
    }

    /// Fills in what belongs to `m`. A placeholder body that only names what the message
    /// carries is left out when the bubble shows the thing itself.
    fn fill(&mut self, m: &mut ChatMessage, labels: &Labels) {
        m.styles = self.styles.remove(&m.id).unwrap_or_default();
        m.preview = self.previews.remove(&m.id);
        m.contacts = self.contacts.remove(&m.id).unwrap_or_default();
        m.view_once = self.view_once.get(&m.id).copied();
        if (!m.contacts.is_empty() && m.body == labels.contact)
            || (m.view_once.is_some() && m.body == labels.view_once)
        {
            m.body.clear();
        }
    }
}

/// Phone numbers as Signal stores them: `+` and digits only.
fn normalize_e164(number: &str) -> String {
    let digits: String = number.chars().filter(char::is_ascii_digit).collect();
    if number.trim_start().starts_with("00") {
        format!("+{}", digits.trim_start_matches("00"))
    } else {
        format!("+{digits}")
    }
}

/// How a message request is answered.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum RequestAnswer {
    /// They may write; they get this account's profile and read receipts from now on.
    Accept,
    /// Nothing more from them arrives, and calls from them do not ring.
    Block,
    /// The conversation goes; if they write again, it is a request again.
    Delete,
}

/// What looking someone up by number or username found.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum FindOutcome {
    /// The conversation with them, made if needed.
    Found(i64),
    /// No Signal account has it, or its owner does not let others find them by it.
    NotFound,
    /// Not a phone number, or not a username Signal allows.
    Invalid,
    /// No connection to Signal.
    Offline,
    /// Signal could not be asked, or asked too often.
    Failed,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SearchHit {
    pub message_id: i64,
    pub thread_id: i64,
    pub title: String,
    pub body: String,
    pub time: i64,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct CallPeerInfo {
    pub aci: String,
    pub thread_id: i64,
    pub name: String,
    pub blocked: bool,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct MessageNotification {
    pub thread_id: i64,
    pub title: String,
    pub sender: String,
    pub is_group: bool,
    pub body: String,
    pub time_ms: i64,
    pub preview_mode: i32,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct DecodedCallOffer {
    pub call_id: i64,
    pub video: bool,
    pub opaque: Vec<u8>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct DecodedCallAnswer {
    pub call_id: i64,
    pub opaque: Vec<u8>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct DecodedCallIceUpdate {
    pub call_id: i64,
    pub opaque: Vec<u8>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct DecodedCallHangup {
    pub call_id: i64,
    pub kind: CallHangupKind,
    pub device_id: i32,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct DecodedCallSignaling {
    pub sender_aci: String,
    pub sender_device_id: i32,
    pub age_seconds: i64,
    pub offer: Option<DecodedCallOffer>,
    pub answer: Option<DecodedCallAnswer>,
    pub ice_updates: Vec<DecodedCallIceUpdate>,
    pub hangup: Option<DecodedCallHangup>,
    pub busy_call_id: Option<i64>,
    pub opaque: Option<Vec<u8>>,
}

/// High-level events pushed from [`StillEngine`] up to Android (`SignalClient` / `Notifier` / `Calls`)
/// or desktop UI.
pub trait EngineEventSink: Send + Sync {
    fn on_connection_state(&self, _label: String) {}
    fn on_data_changed(&self) {}
    fn on_new_message(&self, _notification: MessageNotification) {}
    fn on_read_elsewhere(&self, _thread_id: i64) {}
    fn on_typing(&self, _thread_id: i64, _started: bool) {}
    fn on_history_status(&self, _status: Option<String>) {}
    fn on_link_transfer_status(&self, _status: Option<String>) {}
    fn on_link_state(&self, _state: LinkState) {}
    fn on_incoming_call(&self, _call: DecodedCallSignaling) {}
    fn on_group_call_update(&self, _thread_id: i64, _era_id: Option<String>) {}
}

#[derive(Debug, Default)]
pub struct NoopEngineEventSink;
impl EngineEventSink for NoopEngineEventSink {}

// --- Internal running session state ---

struct RunningSession {
    aci: String,
    device_id: i32,
    password: Zeroizing<String>,
    processor: Arc<EnvelopeProcessor>,
    attachments: Arc<AttachmentManager>,
    directory: Arc<Directory>,
    send_queue: Arc<SendQueue>,
    receive_loop: Arc<ReceiveLoop>,
    unauth_ws: Arc<AsyncMutex<Option<Arc<ChatConnection>>>>,
    send_notify: Arc<Notify>,
    expiry_notify: Arc<Notify>,
    stop_tx: watch::Sender<bool>,
    stop_rx: watch::Receiver<bool>,
    bridge_slot: Arc<StdMutex<Option<Weak<RunningSession>>>>,
}

/// Unified Still client engine.
pub struct StillEngine {
    store: StillStore,
    transport: Arc<SignalTransport>,
    attachments_dir: PathBuf,
    legacy_db_pending_purge: Arc<StdMutex<Option<PathBuf>>>,
    power: Arc<dyn PlatformPower>,
    events: Arc<dyn EngineEventSink>,
    labels: Arc<SharedLabels>,
    runtime: Runtime,
    session: StdMutex<Option<Arc<RunningSession>>>,
    link_task: StdMutex<Option<JoinHandle<()>>>,
    link_other_cancel: Arc<AtomicBool>,
    /// Media of a backup being restored, by file name, until the app hands each file in.
    backup_media: StdMutex<std::collections::HashMap<String, Vec<crate::history::PendingMedia>>>,
}

impl StillEngine {
    /// Opens the post-quantum-encrypted database at `db_path`, migrating any legacy plaintext
    /// Room v12 SQLite database at `legacy_plaintext_path` atomically on first launch and
    /// encrypting any legacy plaintext attachments into `AttachmentVault`.
    pub fn open_or_migrate(
        db_path: impl AsRef<Path>,
        legacy_plaintext_path: Option<&Path>,
        attachments_dir: impl AsRef<Path>,
        raw_key: &[u8],
        power: Arc<dyn PlatformPower>,
        events: Arc<dyn EngineEventSink>,
    ) -> Result<Self> {
        if raw_key.len() != DB_KEY_LEN {
            return Err(still_store::StoreError::InvalidKeyLength(raw_key.len()).into());
        }
        let key = Zeroizing::new({
            let mut k = [0u8; DB_KEY_LEN];
            k.copy_from_slice(raw_key);
            k
        });

        let db_path = db_path.as_ref();
        let attachments_dir = attachments_dir.as_ref().to_path_buf();
        std::fs::create_dir_all(&attachments_dir).map_err(still_store::StoreError::from)?;

        if !db_path.exists()
            && let Some(legacy) = legacy_plaintext_path
            && is_plaintext_sqlite(legacy)
        {
            log::info!("Migrating legacy plaintext Room v12 database to PQ encrypted store");
            migrate_plaintext_to_encrypted(legacy, db_path, &*key)?;
            log::info!(
                "Encrypted store created; legacy plaintext DB retained until first live Signal connection"
            );
        }

        let store = StillStore::open(db_path, &*key)?;

        // Retain any legacy plaintext DB and legacy plaintext attachments until Signal accepts our
        // migrated credentials live (`ConnectionState::Connected` triggers async purge + vaulting).
        let legacy_pending = legacy_plaintext_path
            .filter(|p| p.exists())
            .map(Path::to_path_buf);

        let transport = Arc::new(SignalTransport::production()?);
        let runtime = RuntimeBuilder::new_multi_thread()
            .worker_threads(2)
            .enable_all()
            .thread_name("still-rt")
            .build()
            .map_err(|_| SignalError::Config("failed to create tokio runtime"))?;

        Ok(Self {
            store,
            transport,
            attachments_dir,
            legacy_db_pending_purge: Arc::new(StdMutex::new(legacy_pending)),
            power,
            events,
            labels: Arc::default(),
            runtime,
            session: StdMutex::new(None),
            link_task: StdMutex::new(None),
            link_other_cancel: Arc::new(AtomicBool::new(false)),
            backup_media: StdMutex::default(),
        })
    }

    /// Replaces the user-facing text with the platform's translations.
    pub fn set_labels(&self, labels: Labels) {
        self.labels.set(labels);
    }

    /// Removes the migrated plaintext `still.db` (`-wal`, `-shm`, `-journal`) and encrypts any
    /// remaining legacy plaintext attachments into `AttachmentVault` (`.stla`).
    pub fn purge_legacy_plaintext(&self) {
        purge_legacy_db_slot(&self.legacy_db_pending_purge);
        migrate_legacy_attachments(&self.store, &self.attachments_dir);
    }

    /// Notifies `libsignal-net` and `ReceiveLoop` of an Android network change (Wi-Fi / cellular),
    /// flushing DNS caches, evicting any stale unauthenticated socket, and cancelling backoff sleep.
    pub fn notify_network_changed(&self) {
        self.transport.on_network_change();
        if let Some(sess) = self.running_session() {
            let unauth_slot = Arc::clone(&sess.unauth_ws);
            self.runtime.spawn(async move {
                evict_unauth_ws(&unauth_slot).await;
            });
            sess.receive_loop.notify_network_changed();
        }
    }

    pub fn libraries_updated() -> &'static str {
        LIBRARIES_UPDATED
    }

    /// Returns signed-in account metadata, or `None` if not linked/registered yet.
    pub fn account_info(&self) -> Result<Option<AccountInfo>> {
        self.store
            .with_conn(|conn| {
                let acct = AccountDao::new(conn);
                if !acct.is_linked()? {
                    return Ok(None);
                }
                let Some(aci) = acct.aci()? else {
                    return Ok(None);
                };
                Ok(Some(AccountInfo {
                    number: acct.number()?,
                    device_id: acct.device_id()? as i32,
                    aci,
                }))
            })
            .map_err(Into::into)
    }

    /// Starts the persistent receive loop, send queue, prekey refresh, disappearing-message
    /// expiry loop, and pending history import if linked. Restarts cleanly if credentials changed
    /// (e.g. re-link) or if the previous session stopped (e.g. after `AuthFailed`).
    pub fn start_receiving(&self) -> Result<bool> {
        let mut guard = self.session.lock().unwrap();
        let Some(info) = self.account_info()? else {
            return Ok(false);
        };
        let password = self
            .store
            .with_conn(|c| AccountDao::new(c).password())?
            .unwrap_or_default();
        if let Some(existing) = guard.as_ref() {
            if existing.aci == info.aci
                && existing.device_id == info.device_id
                && existing.password == password
                && !*existing.stop_rx.borrow()
            {
                return Ok(true);
            }
            // Previous session exited or credentials changed: tear it down cleanly first.
            let _ = existing.stop_tx.send(true);
            *existing.bridge_slot.lock().unwrap() = None;
            let unauth_slot = Arc::clone(&existing.unauth_ws);
            self.runtime.spawn(async move {
                evict_unauth_ws(&unauth_slot).await;
            });
            self.power.cancel_sleep();
            *guard = None;
        }

        let (stop_tx, stop_rx) = watch::channel(false);
        let send_notify = Arc::new(Notify::new());
        let expiry_notify = Arc::new(Notify::new());
        let unauth_ws: Arc<AsyncMutex<Option<Arc<ChatConnection>>>> =
            Arc::new(AsyncMutex::new(None));

        let attachments = Arc::new(AttachmentManager::new(
            self.store.clone(),
            Arc::clone(&self.transport),
            self.attachments_dir.clone(),
        ));
        let directory = Arc::new(Directory::new(
            self.store.clone(),
            Arc::clone(&self.transport),
        ));
        let send_queue = Arc::new(SendQueue::from_store(
            self.store.clone(),
            Arc::clone(&attachments),
            Arc::clone(&self.power),
        )?);

        // BridgeSink holds a `Weak<RunningSession>` to avoid any strong reference cycle on shutdown.
        let bridge_slot: Arc<StdMutex<Option<Weak<RunningSession>>>> =
            Arc::new(StdMutex::new(None));
        let bridge = Arc::new(EngineBridgeSink {
            store: self.store.clone(),
            transport: Arc::clone(&self.transport),
            attachments_dir: self.attachments_dir.clone(),
            events: Arc::clone(&self.events),
            labels: Arc::clone(&self.labels),
            runtime_handle: self.runtime.handle().clone(),
            session_slot: Arc::clone(&bridge_slot),
            legacy_db_pending_purge: Arc::clone(&self.legacy_db_pending_purge),
            last_prekey_check_ms: AtomicI64::new(0),
            prekey_loop_started: StdMutex::new(false),
        });

        let processor = Arc::new(EnvelopeProcessor::new(
            self.store.clone(),
            info.aci.clone(),
            bridge.clone(),
            Arc::clone(&self.labels),
        ));
        let receive_loop = Arc::new(ReceiveLoop::from_store(
            Arc::clone(&self.transport),
            self.store.clone(),
            Arc::clone(&processor),
            Arc::clone(&self.power),
            bridge,
        )?);

        let session = Arc::new(RunningSession {
            aci: info.aci,
            device_id: info.device_id,
            password,
            processor,
            attachments,
            directory,
            send_queue,
            receive_loop,
            unauth_ws,
            send_notify,
            expiry_notify,
            stop_tx,
            stop_rx: stop_rx.clone(),
            bridge_slot: Arc::clone(&bridge_slot),
        });
        *bridge_slot.lock().unwrap() = Some(Arc::downgrade(&session));
        *guard = Some(Arc::clone(&session));
        drop(guard);

        // 1. Authenticated WebSocket receive loop
        {
            let sess = Arc::clone(&session);
            let rx = stop_rx.clone();
            self.runtime.spawn(async move {
                sess.receive_loop.run(rx).await;
                // Mark session stopped so a subsequent `start_receiving()` (e.g. after re-link)
                // cleanly spins up a fresh session instead of thinking this one is still live.
                let _ = sess.stop_tx.send(true);
            });
        }

        // 2. Outgoing SendQueue worker
        {
            let store = self.store.clone();
            let sess = Arc::clone(&session);
            let transport = Arc::clone(&self.transport);
            let events = Arc::clone(&self.events);
            let mut rx = stop_rx.clone();
            self.runtime.spawn(async move {
                loop {
                    if *rx.borrow() {
                        break;
                    }
                    let mut next_wait: Option<Duration> = None;
                    if let Some(auth_ws) = sess.receive_loop.active_connection().await {
                        let needs_group_fetch = store
                            .with_conn(|c| ChatDao::new(c).has_pending_send_for_unfetched_group())
                            .unwrap_or(false);
                        if needs_group_fetch
                            && sess.directory.refresh_groups(&auth_ws).await.unwrap_or(0) > 0
                        {
                            events.on_data_changed();
                        }
                        let unauth = get_or_connect_unauth(&transport, &sess.unauth_ws).await;
                        match sess.send_queue.drain(&auth_ws, unauth.as_deref()).await {
                            Ok(wait) => {
                                next_wait = wait;
                                events.on_data_changed();
                            }
                            Err(e) => {
                                log::warn!("send queue drain error: {e}");
                                next_wait = Some(Duration::from_secs(10));
                            }
                        }
                    }
                    match next_wait {
                        Some(wait) => {
                            tokio::select! {
                                _ = sess.send_notify.notified() => {}
                                _ = tokio::time::sleep(wait) => {}
                                _ = rx.changed() => {}
                            }
                        }
                        None => {
                            tokio::select! {
                                _ = sess.send_notify.notified() => {}
                                _ = rx.changed() => {}
                            }
                        }
                    }
                }
            });
        }

        // 3. Disappearing-message expiry worker
        {
            let store = self.store.clone();
            let sess = Arc::clone(&session);
            let events = Arc::clone(&self.events);
            let labels = Arc::clone(&self.labels);
            let mut rx = stop_rx.clone();
            self.runtime.spawn(async move {
                loop {
                    if *rx.borrow() {
                        break;
                    }
                    let now = now_millis();
                    let expired_threads = store
                        .with_conn(|c| ChatDao::new(c).threads_with_expired(now))
                        .unwrap_or_default();
                    if !expired_threads.is_empty() {
                        let _ = store.transaction(|conn| {
                            let dao = ChatDao::new(conn);
                            dao.delete_expired(now)?;
                            Ok(())
                        });
                        let _ = sess.processor.clean_up();
                        let _ = store.transaction(|conn| {
                            let dao = ChatDao::new(conn);
                            for tid in &expired_threads {
                                let snippet = match dao.last_message(*tid)? {
                                    Some(m) => Some(stored_snippet(&dao, &labels.get(), &m)?),
                                    None => None,
                                };
                                dao.set_snippet(*tid, snippet.as_deref())?;
                            }
                            Ok(())
                        });
                        events.on_data_changed();
                    }
                    let next_ms = store
                        .with_conn(|c| ChatDao::new(c).next_expiry())
                        .ok()
                        .flatten()
                        .unwrap_or(i64::MAX);
                    let wait_ms =
                        next_ms.saturating_sub(now_millis()).clamp(1_000, 3_600_000) as u64;
                    tokio::select! {
                        _ = sess.expiry_notify.notified() => {}
                        _ = tokio::time::sleep(Duration::from_millis(wait_ms)) => {}
                        _ = rx.changed() => {}
                    }
                }
            });
        }

        // 4. Pending link-and-sync history import (no-op unless `history.ephemeral_key` exists)
        {
            let store = self.store.clone();
            let transport = Arc::clone(&self.transport);
            let sess = Arc::clone(&session);
            let events = Arc::clone(&self.events);
            let labels = self.labels.get();
            let rx = stop_rx.clone();
            self.runtime.spawn(async move {
                let has_pending = store
                    .with_conn(|c| {
                        Ok(AccountDao::new(c)
                            .get_bytes(keys::HISTORY_EPHEMERAL_KEY)?
                            .is_some())
                    })
                    .unwrap_or(false);
                if !has_pending {
                    return;
                }
                history::run_if_pending(
                    &transport,
                    &sess.receive_loop,
                    rx,
                    &store,
                    &labels,
                    |status| {
                        events.on_history_status(status.map(ToOwned::to_owned));
                        events.on_data_changed();
                    },
                )
                .await;
                if let Some(auth_ws) = sess.receive_loop.active_connection().await {
                    sess.directory.refresh(&sess.send_queue, &auth_ws).await;
                    sess.send_notify.notify_one();
                    let _ = sess.attachments.fetch_new().await;
                    events.on_data_changed();
                }
            });
        }

        Ok(true)
    }

    pub fn shutdown(&self) {
        if let Some(sess) = self.session.lock().unwrap().take() {
            let _ = sess.stop_tx.send(true);
            *sess.bridge_slot.lock().unwrap() = None;
            let unauth_slot = Arc::clone(&sess.unauth_ws);
            self.runtime.spawn(async move {
                evict_unauth_ws(&unauth_slot).await;
            });
        }
        self.power.cancel_sleep();
        self.cancel_linking();
    }

    fn running_session(&self) -> Option<Arc<RunningSession>> {
        self.session.lock().unwrap().clone()
    }

    fn processor_or_adhoc(&self) -> Result<Arc<EnvelopeProcessor>> {
        if let Some(sess) = self.running_session() {
            return Ok(Arc::clone(&sess.processor));
        }
        let aci = self
            .store
            .with_conn(|c| AccountDao::new(c).aci())?
            .unwrap_or_default();
        Ok(Arc::new(EnvelopeProcessor::new(
            self.store.clone(),
            aci,
            Arc::new(crate::platform::NoopEventSink),
            Arc::clone(&self.labels),
        )))
    }

    // --- Queries ---

    pub fn settings(&self) -> Result<AppSettings> {
        read_settings(&self.store)
    }

    pub fn update_settings(&self, next: AppSettings) -> Result<()> {
        self.store.transaction(|conn| {
            let acct = AccountDao::new(conn);
            acct.put_str(
                keys::SETTING_READ_RECEIPTS,
                if next.read_receipts { "true" } else { "false" },
            )?;
            acct.put_str(
                keys::SETTING_TYPING,
                if next.typing_indicators {
                    "true"
                } else {
                    "false"
                },
            )?;
            acct.put_str(
                SETTING_NOTIFICATIONS,
                if next.notifications { "true" } else { "false" },
            )?;
            for (key, preview, least) in [
                (SETTING_PREVIEW, next.preview, PREVIEW_ALL),
                (SETTING_GROUP_PREVIEW, next.group_preview, PREVIEW_ALL),
                (SETTING_CALL_PREVIEW, next.call_preview, PREVIEW_NAME),
                (
                    SETTING_GROUP_CALL_PREVIEW,
                    next.group_call_preview,
                    PREVIEW_NAME,
                ),
            ] {
                acct.put_i64(key, preview.clamp(least, PREVIEW_NOTHING) as i64)?;
            }
            acct.put_str(
                SETTING_ENTER_SENDS,
                if next.enter_sends { "true" } else { "false" },
            )?;
            acct.put_str(
                SETTING_LARGE_TEXT,
                if next.large_text { "true" } else { "false" },
            )?;
            acct.put_str(
                SETTING_GROUP_MESSAGES,
                if next.group_notifications {
                    "true"
                } else {
                    "false"
                },
            )?;
            acct.put_str(
                SETTING_CALL_NOTIFICATIONS,
                if next.call_notifications {
                    "true"
                } else {
                    "false"
                },
            )?;
            acct.put_str(
                SETTING_GROUP_CALLS,
                if next.group_call_notifications {
                    "true"
                } else {
                    "false"
                },
            )?;
            acct.put_str(
                keys::SETTING_BLOCK_UNKNOWN,
                if next.block_unknown { "true" } else { "false" },
            )?;
            Ok(())
        })?;
        Ok(())
    }

    pub fn threads(&self, archived: bool) -> Result<Vec<ThreadSummary>> {
        let (self_aci, rows) = self.store.with_conn(|conn| {
            let aci = AccountDao::new(conn).aci()?;
            let rows = ChatDao::new(conn).threads(archived)?;
            Ok((aci, rows))
        })?;
        Ok(rows
            .into_iter()
            .map(|r| map_thread_summary(r, self_aci.as_deref(), &self.labels.get()))
            .collect())
    }

    pub fn archived_count(&self) -> Result<i32> {
        Ok(self.store.with_conn(|c| ChatDao::new(c).archived_count())?)
    }

    pub fn thread(&self, id: i64) -> Result<Option<ThreadSummary>> {
        let (self_aci, row) = self.store.with_conn(|conn| {
            let aci = AccountDao::new(conn).aci()?;
            let row = ChatDao::new(conn).thread_summary(id)?;
            Ok((aci, row))
        })?;
        Ok(row.map(|r| map_thread_summary(r, self_aci.as_deref(), &self.labels.get())))
    }

    pub fn contacts(&self) -> Result<Vec<Contact>> {
        let rows = self.store.with_conn(|conn| {
            let self_aci = AccountDao::new(conn).aci()?.unwrap_or_default();
            ChatDao::new(conn).contacts(&self_aci)
        })?;
        Ok(rows
            .into_iter()
            .map(|r| Contact {
                id: r.id,
                name: r.name.unwrap_or_default(),
                number: r.e164,
            })
            .collect())
    }

    /// Finds the Signal account with a phone number as typed, through Signal's contact discovery,
    /// and opens a conversation with it. A number Still already knows is not looked up again.
    pub fn find_by_number(&self, input: &str) -> Result<FindOutcome> {
        let own = self.store.with_conn(|c| AccountDao::new(c).number())?;
        let Some(e164) = crate::numbers::normalize(input, own.as_deref()) else {
            return Ok(FindOutcome::Invalid);
        };
        let known = self.store.with_conn(|c| {
            let dao = ChatDao::new(c);
            Ok(match dao.recipient_id_by_e164(&e164)? {
                Some(id) => dao.recipient(id)?.filter(|r| r.aci.is_some()).map(|r| r.id),
                None => None,
            })
        })?;
        if let Some(id) = known {
            return Ok(FindOutcome::Found(self.thread_with(id)?));
        }
        let Ok(number) = e164.parse::<libsignal_core::E164>() else {
            return Ok(FindOutcome::Invalid);
        };
        let Some(sess) = self.running_session() else {
            return Ok(FindOutcome::Offline);
        };
        let transport = Arc::clone(&self.transport);
        let answer = self.runtime.block_on(async move {
            let auth_ws = sess.receive_loop.active_connection().await?;
            let lookup = async {
                let auth = still_signal::lookup::fetch_directory_auth(&auth_ws).await?;
                transport.lookup_e164(&auth, number).await
            };
            Some(lookup.await)
        });
        let aci = match answer {
            None => return Ok(FindOutcome::Offline),
            Some(Err(e)) => {
                log::warn!("Number lookup failed: {e}");
                return Ok(FindOutcome::Failed);
            }
            Some(Ok(found)) => match found.and_then(|(aci, _)| aci) {
                Some(aci) => aci.service_id_string(),
                None => return Ok(FindOutcome::NotFound),
            },
        };
        let id = self.store.transaction(|c| {
            crate::directory::upsert_recipient(&ChatDao::new(c), &aci, Some(&e164))
        })?;
        Ok(FindOutcome::Found(self.thread_with(id)?))
    }

    /// Finds the Signal account with a username such as "ada.42" and opens a conversation with
    /// it. Only the username's hash is sent, on a connection that does not name this account.
    pub fn find_by_username(&self, input: &str) -> Result<FindOutcome> {
        let username = input.trim().trim_start_matches('@').to_owned();
        if still_signal::lookup::username_hash(&username).is_none() {
            return Ok(FindOutcome::Invalid);
        }
        let Some(sess) = self.running_session() else {
            return Ok(FindOutcome::Offline);
        };
        let transport = Arc::clone(&self.transport);
        let name = username.clone();
        let answer = self.runtime.block_on(async move {
            let unauth = get_or_connect_unauth(&transport, &sess.unauth_ws).await?;
            Some(still_signal::lookup::lookup_username(&unauth, &name).await)
        });
        use still_signal::lookup::UsernameLookup;
        let aci = match answer {
            None => return Ok(FindOutcome::Offline),
            Some(Err(e)) => {
                log::warn!("Username lookup failed: {e}");
                return Ok(FindOutcome::Failed);
            }
            Some(Ok(UsernameLookup::Invalid)) => return Ok(FindOutcome::Invalid),
            Some(Ok(UsernameLookup::NotFound)) => return Ok(FindOutcome::NotFound),
            Some(Ok(UsernameLookup::Found(aci))) => aci.service_id_string(),
        };
        let id = self.store.transaction(|c| {
            let dao = ChatDao::new(c);
            let id = crate::directory::upsert_recipient(&dao, &aci, None)?;
            // Until their profile is known, the conversation is named by the username.
            if let Some(r) = dao.recipient(id)?
                && r.name.is_none()
                && r.profile_name.is_none()
            {
                dao.set_recipient_name(id, Some(&username))?;
            }
            Ok(id)
        })?;
        Ok(FindOutcome::Found(self.thread_with(id)?))
    }

    pub fn thread_with(&self, contact_id: i64) -> Result<i64> {
        let tid = self.processor_or_adhoc()?.thread_with(contact_id)?;
        self.events.on_data_changed();
        Ok(tid)
    }

    pub fn group_members(&self, thread_id: i64) -> Result<Vec<Member>> {
        let labels = self.labels.get();
        let rows = self
            .store
            .with_conn(|c| ChatDao::new(c).group_members(thread_id))?;
        Ok(rows
            .into_iter()
            .map(|r| Member {
                id: r.id,
                name: r.name.or(r.e164).unwrap_or_else(|| labels.unknown.clone()),
            })
            .collect())
    }

    /// The names a message to this group can mention, as the composer offers them: every
    /// member but us, by name. Sending turns `@` and one of them into a mention.
    pub fn mention_names(&self, thread_id: i64) -> Result<Vec<String>> {
        let (self_aci, members) = self.store.with_conn(|conn| {
            Ok((
                AccountDao::new(conn).aci()?,
                ChatDao::new(conn).group_member_names(thread_id)?,
            ))
        })?;
        let mut names: Vec<String> = members
            .into_iter()
            .filter(|(_, aci)| Some(aci) != self_aci.as_ref())
            .map(|(name, _)| name)
            .filter(|name| !name.trim().is_empty())
            .collect();
        names.sort_by_key(|name| name.to_lowercase());
        names.dedup();
        Ok(names)
    }

    pub fn messages(&self, thread_id: i64, limit: i32) -> Result<Vec<ChatMessage>> {
        let labels = self.labels.get();
        let (self_aci, rows, files, polls, mut extras) = self.store.with_conn(|conn| {
            let aci = AccountDao::new(conn).aci()?;
            let dao = ChatDao::new(conn);
            let rows = dao.messages(thread_id, limit.max(1) as i64)?;
            let files = dao.attachments_for_thread(thread_id)?;
            let polls = dao.polls_for_thread(thread_id)?;
            let own = AccountDao::new(conn).number()?;
            let extras = Extras::load(&dao, own.as_deref(), thread_id)?;
            Ok((aci, rows, files, polls, extras))
        })?;
        let mut polls: std::collections::HashMap<i64, ChatPoll> =
            polls.iter().map(|p| (p.message_id, map_poll(p))).collect();

        let mut by_msg: std::collections::HashMap<i64, Vec<ChatAttachment>> =
            std::collections::HashMap::new();
        for f in files {
            let kind = if f.voice_note {
                AttachmentKind::Voice
            } else if f.content_type.starts_with("image/") {
                AttachmentKind::Photo
            } else {
                AttachmentKind::File
            };
            let default_name = match kind {
                AttachmentKind::Photo => &labels.photo,
                AttachmentKind::Voice => &labels.voice_note,
                AttachmentKind::File => &labels.file,
            };
            by_msg
                .entry(f.message_id)
                .or_default()
                .push(ChatAttachment {
                    id: f.id,
                    kind,
                    path: f.local_path,
                    name: f.file_name.unwrap_or_else(|| default_name.to_owned()),
                    size: f.size,
                    content_type: f.content_type,
                });
        }

        Ok(rows
            .into_iter()
            .map(|row| {
                let outgoing = row.sender_id.is_none();
                let sender = if outgoing {
                    None
                } else {
                    Some(
                        row.sender_name
                            .or(row.sender_e164)
                            .unwrap_or_else(|| labels.unknown.clone()),
                    )
                };
                let quote = row.quote_text.map(|qt| {
                    let author = if row.quote_author_aci.as_deref() == self_aci.as_deref()
                        && self_aci.is_some()
                    {
                        labels.you.as_str()
                    } else {
                        row.quote_author_name.as_deref().unwrap_or(&labels.unknown)
                    };
                    format!("{author}: {qt}")
                });
                let attachments = by_msg.remove(&row.id).unwrap_or_default();
                let mut message = ChatMessage {
                    id: row.id,
                    outgoing,
                    sender,
                    body: row.body.unwrap_or_default(),
                    sent_at: row.sent_at,
                    status: row.status.clamp(0, 4),
                    edited: row.edited,
                    quote,
                    reactions: row.reactions,
                    attachments,
                    poll: polls.remove(&row.id),
                    is_event: row.kind == 1,
                    styles: Vec::new(),
                    preview: None,
                    contacts: Vec::new(),
                    view_once: None,
                    unread: row.unread,
                    quote_id: row.quote_target_id,
                };
                extras.fill(&mut message, &labels);
                message
            })
            .collect())
    }

    /// Returns a single message by ID (works for messages older than the default chat page window).
    pub fn message(&self, message_id: i64) -> Result<Option<ChatMessage>> {
        let labels = self.labels.get();
        let lookup = self.store.with_conn(|conn| {
            let dao = ChatDao::new(conn);
            let Some(row) = dao.message(message_id)? else {
                return Ok(None);
            };
            let self_aci = AccountDao::new(conn).aci()?;
            let sender = match row.sender_id {
                None => None,
                Some(sid) => {
                    let rec = dao.recipient(sid)?;
                    Some(
                        rec.and_then(|r| r.name.or(r.profile_name).or(r.e164))
                            .unwrap_or_else(|| labels.unknown.clone()),
                    )
                }
            };
            let quote = match row.quote_text {
                Some(qt) => {
                    let author = match row.quote_author_id {
                        Some(qid) => match dao.recipient(qid)? {
                            Some(r)
                                if r.aci.is_some() && r.aci.as_deref() == self_aci.as_deref() =>
                            {
                                labels.you.clone()
                            }
                            Some(r) => r
                                .name
                                .or(r.profile_name)
                                .or(r.e164)
                                .unwrap_or_else(|| labels.unknown.clone()),
                            None => labels.unknown.clone(),
                        },
                        None => labels.unknown.clone(),
                    };
                    Some(format!("{author}: {qt}"))
                }
                None => None,
            };
            let files = dao.attachments_of(message_id)?;
            let attachments = files
                .into_iter()
                .map(|f| {
                    let kind = if f.voice_note {
                        AttachmentKind::Voice
                    } else if f.content_type.starts_with("image/") {
                        AttachmentKind::Photo
                    } else {
                        AttachmentKind::File
                    };
                    let default_name = match kind {
                        AttachmentKind::Photo => &labels.photo,
                        AttachmentKind::Voice => &labels.voice_note,
                        AttachmentKind::File => &labels.file,
                    };
                    ChatAttachment {
                        id: f.id,
                        kind,
                        path: f.local_path,
                        name: f.file_name.unwrap_or_else(|| default_name.to_owned()),
                        size: f.size,
                        content_type: f.content_type,
                    }
                })
                .collect();
            let mut reactions_stmt =
                conn.prepare("SELECT emoji FROM reaction WHERE messageId = ?1 ORDER BY rowid")?;
            let reaction_list: Vec<String> = reactions_stmt
                .query_map([message_id], |r| r.get::<_, String>(0))?
                .collect::<std::result::Result<Vec<_>, _>>()?;
            let reactions = if reaction_list.is_empty() {
                None
            } else {
                Some(reaction_list.join(" "))
            };
            let mut message = ChatMessage {
                id: row.id,
                outgoing: row.sender_id.is_none(),
                sender,
                body: row.body.unwrap_or_default(),
                sent_at: row.sent_at,
                status: row.status.clamp(0, 4),
                edited: row.edited,
                quote,
                reactions,
                attachments,
                poll: dao.poll(message_id)?.as_ref().map(map_poll),
                is_event: row.kind == 1,
                styles: Vec::new(),
                preview: None,
                contacts: Vec::new(),
                view_once: None,
                unread: row.unread,
                quote_id: None,
            };
            let own = AccountDao::new(conn).number()?;
            Extras::load(&dao, own.as_deref(), row.thread_id)?.fill(&mut message, &labels);
            Ok(Some(message))
        })?;
        Ok(lookup)
    }

    /// Every draft kept, as (conversation, text).
    pub fn drafts(&self) -> Result<Vec<(i64, String)>> {
        Ok(self.store.with_conn(|conn| ChatDao::new(conn).drafts())?)
    }

    /// Keeps what was typed but not sent in a conversation, across restarts; empty removes it.
    /// Does not announce a change: nothing on screen depends on it.
    pub fn set_draft(&self, thread_id: i64, body: &str) -> Result<()> {
        Ok(self
            .store
            .with_conn(|conn| ChatDao::new(conn).set_draft(thread_id, body))?)
    }

    /// Who reacted to a message, and with what; the user is named as "You".
    pub fn reactions(&self, message_id: i64) -> Result<Vec<ReactionInfo>> {
        let labels = self.labels.get();
        let rows = self
            .store
            .with_conn(|conn| ChatDao::new(conn).reactions_with_names(message_id))?;
        let self_aci = self.store.with_conn(|conn| AccountDao::new(conn).aci())?;
        Ok(rows
            .into_iter()
            .map(|r| {
                let own =
                    r.reactor_id == 0 || (r.reactor_aci.is_some() && r.reactor_aci == self_aci);
                ReactionInfo {
                    name: if own {
                        labels.you.clone()
                    } else {
                        r.reactor_name.unwrap_or_else(|| labels.unknown.clone())
                    },
                    emoji: r.emoji,
                }
            })
            .collect())
    }

    /// When a message was sent, received and edited, and for an outgoing one who got and read it.
    pub fn message_info(&self, message_id: i64) -> Result<Option<MessageInfo>> {
        let labels = self.labels.get();
        Ok(self.store.with_conn(|conn| {
            let dao = ChatDao::new(conn);
            let Some(row) = dao.message(message_id)? else {
                return Ok(None);
            };
            let is_group = dao
                .thread(row.thread_id)?
                .is_some_and(|t| t.group_id.is_some());
            let outgoing = row.sender_id.is_none();
            let mut recipients: Vec<ReceiptInfo> = if outgoing {
                dao.receipts(message_id)?
                    .into_iter()
                    .map(|r| ReceiptInfo {
                        name: r.name.unwrap_or_else(|| labels.unknown.clone()),
                        delivered_at: r.delivered_at,
                        read_at: r.read_at,
                    })
                    .collect()
            } else {
                Vec::new()
            };
            recipients.sort_by(|a, b| {
                b.read_at
                    .is_some()
                    .cmp(&a.read_at.is_some())
                    .then(b.delivered_at.is_some().cmp(&a.delivered_at.is_some()))
                    .then(a.name.to_lowercase().cmp(&b.name.to_lowercase()))
            });
            Ok(Some(MessageInfo {
                outgoing,
                sent_at: row.sent_at,
                received_at: row.received_at,
                edited_at: row.edited.then_some(row.revision_at).flatten(),
                status: row.status.clamp(0, 4),
                is_group,
                recipients,
            }))
        })?)
    }

    /// A view-once message was opened and closed here: deletes what it showed, and tells our
    /// other devices so that they let it go too.
    pub fn view_once_opened(&self, message_id: i64) -> Result<()> {
        let sender = self.store.transaction(|conn| {
            let dao = ChatDao::new(conn);
            let Some(row) = dao.message(message_id)? else {
                return Ok(None);
            };
            if dao.view_once(message_id)?.is_none() {
                return Ok(None);
            }
            crate::processor::forget_view_once(&dao, message_id)?;
            let aci = match row.sender_id {
                Some(sid) => dao.recipient(sid)?.and_then(|r| r.aci),
                None => None,
            };
            Ok(aci.map(|a| (a, row.sent_at)))
        })?;
        self.events.on_data_changed();
        if let (Some((aci, sent_at)), Some(sess)) = (sender, self.running_session()) {
            self.runtime.spawn(async move {
                if let Some(auth_ws) = sess.receive_loop.active_connection().await {
                    sess.send_queue
                        .send_view_once_open(&auth_ws, &aci, sent_at as u64)
                        .await;
                }
            });
        }
        Ok(())
    }

    /// Who chose each option of a poll, by name and in the order they voted; empty when the
    /// message carries no poll.
    pub fn poll_voters(&self, message_id: i64) -> Result<Vec<Vec<String>>> {
        let labels = self.labels.get();
        let voters = self.store.with_conn(|conn| {
            let dao = ChatDao::new(conn);
            let Some(poll) = dao.poll(message_id)? else {
                return Ok(Vec::new());
            };
            let mut names = std::collections::HashMap::new();
            for vote in &poll.votes {
                let name = if vote.voter_id == 0 {
                    labels.you.clone()
                } else {
                    dao.recipient(vote.voter_id)?
                        .and_then(|r| r.name.or(r.profile_name).or(r.e164))
                        .unwrap_or_else(|| labels.unknown.clone())
                };
                names.insert(vote.voter_id, name);
            }
            Ok((0u32..)
                .take(poll.options.len())
                .map(|position| {
                    poll.votes
                        .iter()
                        .filter(|v| v.positions.contains(&position))
                        .map(|v| names[&v.voter_id].clone())
                        .collect()
                })
                .collect())
        })?;
        Ok(voters)
    }

    pub fn search(&self, query: &str) -> Result<Vec<SearchHit>> {
        let labels = self.labels.get();
        let trimmed = query.trim();
        if trimmed.chars().count() < 2 {
            return Ok(Vec::new());
        }
        let (self_aci, rows) = self.store.with_conn(|conn| {
            let aci = AccountDao::new(conn).aci()?;
            let rows = ChatDao::new(conn).search(trimmed)?;
            Ok((aci, rows))
        })?;
        Ok(rows
            .into_iter()
            .map(|r| {
                let title = if r.group_id.is_some() {
                    r.title.unwrap_or_else(|| labels.unnamed_group.clone())
                } else if r.aci.is_some() && r.aci == self_aci {
                    labels.note_to_self.clone()
                } else {
                    r.name.unwrap_or_else(|| labels.unknown_contact.clone())
                };
                SearchHit {
                    message_id: r.message_id,
                    thread_id: r.thread_id,
                    title,
                    body: r.body,
                    time: r.sent_at,
                }
            })
            .collect())
    }

    /// Computes Signal's 60-digit safety number for a 1:1 thread using `libsignal-protocol`.
    pub fn safety_number(&self, thread_id: i64) -> Result<Option<String>> {
        let data = self.store.with_conn(|conn| {
            let acct = AccountDao::new(conn);
            let Some(self_aci_str) = acct.aci()? else {
                return Ok(None);
            };
            let Some(ours) = acct.identity_key_pair(AccountKind::Aci)? else {
                return Ok(None);
            };
            let dao = ChatDao::new(conn);
            let Some(rid) = dao.thread(thread_id)?.and_then(|t| t.recipient_id) else {
                return Ok(None);
            };
            let Some(their_aci_str) = dao.recipient(rid)?.and_then(|r| r.aci) else {
                return Ok(None);
            };
            Ok(Some((self_aci_str, ours, their_aci_str)))
        })?;
        let Some((self_aci_str, ours, their_aci_str)) = data else {
            return Ok(None);
        };
        let Some(self_aci) = parse_aci(Some(&self_aci_str), None) else {
            return Ok(None);
        };
        let Some(their_aci) = parse_aci(Some(&their_aci_str), None) else {
            return Ok(None);
        };
        let Some(theirs) = self
            .store
            .protocol_store(AccountKind::Aci)
            .stored_identity_key(&their_aci_str)?
        else {
            return Ok(None);
        };
        let local_id = libsignal_core::ServiceId::Aci(self_aci).service_id_binary();
        let remote_id = libsignal_core::ServiceId::Aci(their_aci).service_id_binary();
        let fp = Fingerprint::new(2, 5200, &local_id, ours.identity_key(), &remote_id, &theirs)
            .map_err(|_| SignalError::Crypto("fingerprint computation failed"))?;
        Ok(Some(fp.display.to_string()))
    }

    /// Decrypts a local attachment file from `AttachmentVault` (with fallback for legacy plaintext).
    pub fn read_attachment_bytes(&self, local_path: &str) -> Result<Vec<u8>> {
        let manager = AttachmentManager::new(
            self.store.clone(),
            Arc::clone(&self.transport),
            self.attachments_dir.clone(),
        );
        Ok(manager
            .read_attachment_bytes(Path::new(local_path))?
            .to_vec())
    }

    /// Streams decryption of a local attachment file into `dest_path` without buffering the whole
    /// attachment in RAM (for launching external file viewers safely on large attachments).
    pub fn decrypt_attachment_to_file(&self, local_path: &str, dest_path: &str) -> Result<()> {
        let manager = AttachmentManager::new(
            self.store.clone(),
            Arc::clone(&self.transport),
            self.attachments_dir.clone(),
        );
        manager.decrypt_attachment_to_file(Path::new(local_path), Path::new(dest_path))
    }

    // --- Commands ---

    pub fn send_text(&self, thread_id: i64, text: &str, reply_to: Option<i64>) -> Result<()> {
        self.processor_or_adhoc()?
            .outgoing(thread_id, Some(text), reply_to, None, None)?;
        if let Some(sess) = self.running_session() {
            sess.expiry_notify.notify_one();
            sess.send_notify.notify_one();
        }
        self.events.on_data_changed();
        Ok(())
    }

    /// Queues a poll. Signal drops one outside its limits, so those are checked here.
    pub fn send_poll(
        &self,
        thread_id: i64,
        question: &str,
        options: &[String],
        allow_multiple: bool,
    ) -> Result<()> {
        const MAX_CHARS: usize = 100;
        let valid =
            |text: &str| !text.trim().is_empty() && text.trim().encode_utf16().count() <= MAX_CHARS;
        if !valid(question)
            || !(2..=10).contains(&options.len())
            || !options.iter().all(|o| valid(o))
        {
            return Err(SignalError::Config("poll is outside Signal's limits").into());
        }
        let question = question.trim();
        let poll = PollRow {
            message_id: 0,
            question: question.to_owned(),
            allow_multiple,
            ended: false,
            options: options.iter().map(|o| o.trim().to_owned()).collect(),
            votes: Vec::new(),
        };
        self.processor_or_adhoc()?
            .outgoing(thread_id, Some(question), None, None, Some(poll))?;
        if let Some(sess) = self.running_session() {
            sess.expiry_notify.notify_one();
            sess.send_notify.notify_one();
        }
        self.events.on_data_changed();
        Ok(())
    }

    /// Streams encryption of a picked or recorded file into `AttachmentVault` (`.stla`), queues
    /// the outgoing message, deletes the plaintext source file only after DB commit, and wakes
    /// the send and expiry queues.
    pub fn send_file(
        &self,
        thread_id: i64,
        source_path: &str,
        content_type: &str,
        file_name: Option<&str>,
        voice_note: bool,
    ) -> Result<()> {
        const MAX_OUTGOING_FILE_BYTES: u64 = 100 * 1024 * 1024;
        let src = Path::new(source_path);
        let file_len = std::fs::metadata(src)
            .map_err(still_store::StoreError::from)?
            .len();
        if file_len > MAX_OUTGOING_FILE_BYTES {
            return Err(SignalError::Config("attachment exceeds 100 MiB Signal limit").into());
        }
        let manager = AttachmentManager::new(
            self.store.clone(),
            Arc::clone(&self.transport),
            self.attachments_dir.clone(),
        );
        let mut suffix = [0u8; 8];
        rand::RngCore::fill_bytes(&mut rand::rng(), &mut suffix);
        let stem = format!("out-{}-{}", now_millis(), hex::encode(suffix));
        let (vault_path, size_u64) = manager.vault_outgoing_file(&stem, src)?;
        let size = size_u64 as i64;

        let commit = self.processor_or_adhoc()?.outgoing(
            thread_id,
            None,
            None,
            Some(AttachmentRow {
                id: 0,
                message_id: 0,
                pointer: None,
                content_type: content_type.to_owned(),
                file_name: file_name.map(ToOwned::to_owned),
                size,
                voice_note,
                local_path: Some(vault_path.to_string_lossy().into_owned()),
            }),
            None,
        );
        if let Err(err) = commit {
            let _ = std::fs::remove_file(&vault_path);
            return Err(err);
        }
        // Delete the plaintext staging file only after the encrypted vault copy is committed in DB.
        let _ = std::fs::remove_file(src);

        if let Some(sess) = self.running_session() {
            sess.expiry_notify.notify_one();
            sess.send_notify.notify_one();
        }
        self.events.on_data_changed();
        Ok(())
    }

    /// Sends copies of messages to other conversations, oldest first: their text, and each file
    /// that is on this phone. Polls, view-once messages and timeline events are not copied.
    /// Returns how many files were left out because they had not been downloaded.
    pub fn forward(&self, message_ids: &[i64], thread_ids: &[i64]) -> Result<u32> {
        struct Copy {
            text: Option<String>,
            files: Vec<AttachmentRow>,
        }
        let mut skipped = 0u32;
        let mut copies = self.store.with_conn(|conn| {
            let dao = ChatDao::new(conn);
            let mut out = Vec::new();
            for &id in message_ids {
                let Some(row) = dao.message(id)? else {
                    continue;
                };
                if row.kind != still_store::chats::MESSAGE_KIND_NORMAL
                    || dao.poll(id)?.is_some()
                    || dao.view_once(id)?.is_some()
                {
                    continue;
                }
                let mut files = Vec::new();
                for file in dao.attachments_of(id)? {
                    if file.local_path.is_some() {
                        files.push(file);
                    } else {
                        skipped += 1;
                    }
                }
                let text = row.body.filter(|b| !b.trim().is_empty());
                out.push((row.sent_at, Copy { text, files }));
            }
            Ok(out)
        })?;
        copies.sort_by_key(|(sent_at, _)| *sent_at);

        let manager = AttachmentManager::new(
            self.store.clone(),
            Arc::clone(&self.transport),
            self.attachments_dir.clone(),
        );
        let processor = self.processor_or_adhoc()?;
        for &thread_id in thread_ids {
            for (_, copy) in &copies {
                if copy.files.is_empty() {
                    if let Some(text) = copy.text.as_deref() {
                        processor.outgoing(thread_id, Some(text), None, None, None)?;
                    }
                    continue;
                }
                for (i, file) in copy.files.iter().enumerate() {
                    let Some(local) = file.local_path.as_deref() else {
                        continue;
                    };
                    // Each copy gets its own encrypted file, so that deleting one leaves the others.
                    let bytes = manager.read_attachment_bytes(Path::new(local))?;
                    let mut suffix = [0u8; 8];
                    rand::RngCore::fill_bytes(&mut rand::rng(), &mut suffix);
                    let stem = format!("fwd-{}-{}", now_millis(), hex::encode(suffix));
                    let vault_path = manager.vault_outgoing_bytes(&stem, &bytes)?;
                    let text = if i == 0 { copy.text.as_deref() } else { None };
                    let row = AttachmentRow {
                        id: 0,
                        message_id: 0,
                        pointer: None,
                        content_type: file.content_type.clone(),
                        file_name: file.file_name.clone(),
                        size: bytes.len() as i64,
                        voice_note: file.voice_note,
                        local_path: Some(vault_path.to_string_lossy().into_owned()),
                    };
                    if let Err(err) = processor.outgoing(thread_id, text, None, Some(row), None) {
                        let _ = std::fs::remove_file(&vault_path);
                        return Err(err);
                    }
                }
            }
        }
        if let Some(sess) = self.running_session() {
            sess.expiry_notify.notify_one();
            sess.send_notify.notify_one();
        }
        self.events.on_data_changed();
        Ok(skipped)
    }

    pub fn retry_message(&self, message_id: i64, thread_id: i64) -> Result<()> {
        if let Some(sess) = self.running_session() {
            log::info!("Retry requested for failed message");
            sess.send_queue
                .approve_identity_and_retry(message_id, thread_id)?;
            sess.send_notify.notify_one();
            self.events.on_data_changed();
        } else {
            log::warn!("Retry requested while session is not running");
        }
        Ok(())
    }

    pub fn download_attachment(&self, attachment_id: i64) {
        let Some(sess) = self.running_session() else {
            return;
        };
        let events = Arc::clone(&self.events);
        self.runtime.spawn(async move {
            if sess
                .attachments
                .fetch_by_id(attachment_id)
                .await
                .unwrap_or(false)
            {
                events.on_data_changed();
            }
        });
    }

    pub fn mark_read(&self, thread_id: i64) -> Result<()> {
        let (unread, was_marked) = self.store.transaction(|conn| {
            let dao = ChatDao::new(conn);
            let was_marked = dao.is_marked_unread(thread_id)?;
            let mut unread = dao.mark_thread_read(thread_id, now_millis())?;
            // Who wrote a message request learns nothing until it is accepted; the read
            // receipts follow then.
            if dao.is_request(thread_id)? {
                unread.clear();
            }
            Ok((unread, was_marked))
        })?;
        self.events.on_data_changed();
        if was_marked {
            self.sync_storage_soon();
        }
        if !unread.is_empty()
            && let Some(sess) = self.running_session()
        {
            sess.expiry_notify.notify_one();
            let transport = Arc::clone(&self.transport);
            self.runtime.spawn(async move {
                if let Some(auth_ws) = sess.receive_loop.active_connection().await {
                    let unauth = get_or_connect_unauth(&transport, &sess.unauth_ws).await;
                    sess.send_queue
                        .send_read(&auth_ws, unauth.as_deref(), &unread)
                        .await;
                }
            });
        }
        Ok(())
    }

    /// Marks a conversation unread, as Signal's "Mark unread" does, here and in the account.
    pub fn mark_unread(&self, thread_id: i64) -> Result<()> {
        let marked = self
            .store
            .transaction(|c| ChatDao::new(c).mark_thread_unread(thread_id))?;
        self.events.on_data_changed();
        if marked {
            self.sync_storage_soon();
        }
        Ok(())
    }

    /// Writes pins and marks changed here to the account, now or once connected.
    fn sync_storage_soon(&self) {
        // Without a connection, the refresh after connecting passes it on.
        if let Some(sess) = self.running_session() {
            sess.directory.retry_pins_now();
            let events = Arc::clone(&self.events);
            self.runtime.spawn(async move {
                if let Some(auth_ws) = sess.receive_loop.active_connection().await {
                    sess.directory.refresh(&sess.send_queue, &auth_ws).await;
                    events.on_data_changed();
                }
            });
        }
    }

    pub fn react(&self, message_id: i64, emoji: &str) {
        let Some(sess) = self.running_session() else {
            return;
        };
        let emoji = emoji.to_owned();
        let transport = Arc::clone(&self.transport);
        let events = Arc::clone(&self.events);
        self.runtime.spawn(async move {
            if let Some(auth_ws) = sess.receive_loop.active_connection().await {
                let unauth = get_or_connect_unauth(&transport, &sess.unauth_ws).await;
                let _ = sess
                    .send_queue
                    .react(&auth_ws, unauth.as_deref(), message_id, &emoji)
                    .await;
                events.on_data_changed();
            }
        });
    }

    /// Chooses one option of a poll, or drops it if it was chosen.
    pub fn vote(&self, message_id: i64, position: u32) {
        let Some(sess) = self.running_session() else {
            return;
        };
        let transport = Arc::clone(&self.transport);
        let events = Arc::clone(&self.events);
        self.runtime.spawn(async move {
            if let Some(auth_ws) = sess.receive_loop.active_connection().await {
                let unauth = get_or_connect_unauth(&transport, &sess.unauth_ws).await;
                let _ = sess
                    .send_queue
                    .vote(&auth_ws, unauth.as_deref(), message_id, position, || {
                        events.on_data_changed()
                    })
                    .await;
                events.on_data_changed();
            }
        });
    }

    /// Ends one of our own polls for everyone.
    pub fn end_poll(&self, message_id: i64) {
        let Some(sess) = self.running_session() else {
            return;
        };
        let Some((msg, thread)) = self.own_message(message_id) else {
            return;
        };
        let transport = Arc::clone(&self.transport);
        let events = Arc::clone(&self.events);
        self.runtime.spawn(async move {
            if let Some(auth_ws) = sess.receive_loop.active_connection().await {
                let unauth = get_or_connect_unauth(&transport, &sess.unauth_ws).await;
                let at = now_millis();
                if matches!(
                    sess.send_queue
                        .end_poll(&auth_ws, unauth.as_deref(), &thread, msg.sent_at, at)
                        .await,
                    Ok(true)
                ) {
                    let _ = sess.processor.end_poll_locally(message_id, at);
                    events.on_data_changed();
                }
            }
        });
    }

    /// A message this account wrote, with its conversation.
    fn own_message(&self, message_id: i64) -> Option<(MessageRow, ThreadRow)> {
        self.store
            .with_conn(|conn| {
                let dao = ChatDao::new(conn);
                let Some(msg) = dao.message(message_id)?.filter(|m| m.sender_id.is_none()) else {
                    return Ok(None);
                };
                Ok(dao.thread(msg.thread_id)?.map(|thread| (msg, thread)))
            })
            .ok()
            .flatten()
    }

    pub fn edit_message(&self, message_id: i64, text: &str) {
        let Some(sess) = self.running_session() else {
            return;
        };
        let Some((msg, thread)) = self.own_message(message_id) else {
            return;
        };
        let text = text.to_owned();
        let transport = Arc::clone(&self.transport);
        let events = Arc::clone(&self.events);
        self.runtime.spawn(async move {
            if let Some(auth_ws) = sess.receive_loop.active_connection().await {
                let unauth = get_or_connect_unauth(&transport, &sess.unauth_ws).await;
                let rev_ts = now_millis();
                if matches!(
                    sess.send_queue
                        .send_edit(
                            &auth_ws,
                            unauth.as_deref(),
                            &thread,
                            msg.sent_at,
                            msg.expires_in,
                            &text,
                            rev_ts,
                        )
                        .await,
                    Ok(true)
                ) {
                    let _ = sess.processor.edit_locally(message_id, &text, rev_ts);
                    events.on_data_changed();
                }
            }
        });
    }

    pub fn delete_for_me(&self, message_id: i64) -> Result<()> {
        self.processor_or_adhoc()?.delete_locally(message_id)?;
        self.events.on_data_changed();
        Ok(())
    }

    pub fn delete_for_everyone(&self, message_id: i64) {
        let Some(sess) = self.running_session() else {
            return;
        };
        let Some((msg, thread)) = self.own_message(message_id) else {
            return;
        };
        let transport = Arc::clone(&self.transport);
        let events = Arc::clone(&self.events);
        self.runtime.spawn(async move {
            if let Some(auth_ws) = sess.receive_loop.active_connection().await {
                let unauth = get_or_connect_unauth(&transport, &sess.unauth_ws).await;
                if matches!(
                    sess.send_queue
                        .delete_for_everyone(&auth_ws, unauth.as_deref(), &thread, msg.sent_at)
                        .await,
                    Ok(true)
                ) {
                    let _ = sess.processor.delete_locally(message_id);
                    events.on_data_changed();
                }
            }
        });
    }

    pub fn clear_conversation(&self, thread_id: i64) -> Result<()> {
        self.processor_or_adhoc()?.clear_conversation(thread_id)?;
        self.events.on_data_changed();
        self.sync_storage_soon();
        Ok(())
    }

    pub fn set_muted(&self, thread_id: i64, muted: bool) -> Result<()> {
        self.store
            .with_conn(|c| ChatDao::new(c).set_muted(thread_id, muted))?;
        self.events.on_data_changed();
        Ok(())
    }

    pub fn set_pinned(&self, thread_id: i64, pinned: bool) -> Result<()> {
        self.store.transaction(|c| {
            let dao = ChatDao::new(c);
            dao.set_pinned(thread_id, pinned)?;
            dao.add_pending_pin(thread_id, pinned)
        })?;
        self.events.on_data_changed();
        self.sync_storage_soon();
        Ok(())
    }

    pub fn set_blocked(&self, thread_id: i64, blocked: bool) -> Result<()> {
        self.store
            .with_conn(|c| ChatDao::new(c).set_blocked(thread_id, blocked))?;
        self.events.on_data_changed();
        Ok(())
    }

    /// Answers a message request, here and on the account's other devices. Accepting gives the
    /// person this account's profile and the read receipts held back until now.
    pub fn answer_request(&self, thread_id: i64, answer: RequestAnswer) -> Result<()> {
        use still_signal::proto::signalservice::sync_message::message_request_response::Type;
        let (thread, owed) = self.store.transaction(|c| {
            let dao = ChatDao::new(c);
            let Some(thread) = dao.thread(thread_id)? else {
                return Ok((None, Vec::new()));
            };
            let mut owed = Vec::new();
            match answer {
                RequestAnswer::Accept => {
                    match thread.recipient_id {
                        Some(rid) => {
                            dao.accept_recipient(rid)?;
                        }
                        None => dao.drop_request(thread_id)?,
                    }
                    dao.set_blocked(thread_id, false)?;
                    owed = dao.received_messages(thread_id)?;
                }
                RequestAnswer::Block => {
                    dao.drop_request(thread_id)?;
                    dao.set_blocked(thread_id, true)?;
                }
                // The mark stays, so that more from them is a request again.
                RequestAnswer::Delete => {}
            }
            Ok((Some(thread), owed))
        })?;
        let Some(thread) = thread else {
            return Ok(());
        };
        if answer == RequestAnswer::Delete {
            self.processor_or_adhoc()?.clear_conversation(thread_id)?;
        }
        self.events.on_data_changed();
        let Some(sess) = self.running_session() else {
            return Ok(());
        };
        let transport = Arc::clone(&self.transport);
        self.runtime.spawn(async move {
            let Some(auth_ws) = sess.receive_loop.active_connection().await else {
                return;
            };
            let kind = match answer {
                RequestAnswer::Accept => Type::Accept,
                RequestAnswer::Block => Type::Block,
                RequestAnswer::Delete => Type::Delete,
            };
            sess.send_queue
                .send_request_answer(&auth_ws, &thread, kind)
                .await;
            if answer == RequestAnswer::Accept {
                let unauth = get_or_connect_unauth(&transport, &sess.unauth_ws).await;
                sess.send_queue
                    .send_profile_key(&auth_ws, unauth.as_deref(), &thread)
                    .await;
                if !owed.is_empty() {
                    sess.send_queue
                        .send_read(&auth_ws, unauth.as_deref(), &owed)
                        .await;
                }
            }
        });
        Ok(())
    }

    /// Archives a conversation or takes it out, here and in the account. As in Signal, an
    /// archived conversation is no longer pinned.
    pub fn set_archived(&self, thread_id: i64, archived: bool) -> Result<()> {
        self.store.transaction(|c| {
            let dao = ChatDao::new(c);
            dao.set_archived(thread_id, archived)?;
            dao.add_pending_flag(thread_id, Flag::Archived, archived)?;
            if archived && dao.thread(thread_id)?.is_some_and(|t| t.pinned) {
                dao.set_pinned(thread_id, false)?;
                dao.add_pending_pin(thread_id, false)?;
            }
            Ok(())
        })?;
        self.events.on_data_changed();
        self.sync_storage_soon();
        Ok(())
    }

    pub fn set_timer(&self, thread_id: i64, seconds: i32) {
        let Some(sess) = self.running_session() else {
            return;
        };
        let is_group = self
            .store
            .with_conn(|c| {
                Ok(ChatDao::new(c)
                    .thread(thread_id)?
                    .and_then(|t| t.group_master_key)
                    .is_some())
            })
            .unwrap_or(false);
        let transport = Arc::clone(&self.transport);
        let events = Arc::clone(&self.events);
        self.runtime.spawn(async move {
            let Some(auth_ws) = sess.receive_loop.active_connection().await else {
                return;
            };
            let unauth = get_or_connect_unauth(&transport, &sess.unauth_ws).await;
            if is_group {
                if let Ok((signed, former)) = sess
                    .directory
                    .change_group_timer(&auth_ws, thread_id, seconds.max(0) as u32)
                    .await
                {
                    sess.send_queue
                        .announce_group_change(
                            &auth_ws,
                            unauth.as_deref(),
                            thread_id,
                            Some(signed),
                            &former,
                        )
                        .await;
                    events.on_data_changed();
                }
            } else {
                let _ = sess
                    .send_queue
                    .set_timer(&auth_ws, unauth.as_deref(), thread_id, seconds.max(0))
                    .await;
                events.on_data_changed();
            }
        });
    }

    pub fn typing(&self, thread_id: i64, started: bool) {
        let Some(sess) = self.running_session() else {
            return;
        };
        let transport = Arc::clone(&self.transport);
        self.runtime.spawn(async move {
            if let Some(auth_ws) = sess.receive_loop.active_connection().await {
                let unauth = get_or_connect_unauth(&transport, &sess.unauth_ws).await;
                sess.send_queue
                    .send_typing(&auth_ws, unauth.as_deref(), thread_id, started)
                    .await;
            }
        });
    }

    pub fn create_group(&self, name: &str, contact_ids: &[i64]) -> Result<Option<i64>> {
        let Some(sess) = self.running_session() else {
            return Ok(None);
        };
        let name = name.to_owned();
        let ids = contact_ids.to_vec();
        let transport = Arc::clone(&self.transport);
        let events = Arc::clone(&self.events);
        let created = self.runtime.block_on(async move {
            let auth_ws = sess.receive_loop.active_connection().await?;
            let tid = sess
                .directory
                .create_group(&auth_ws, &name, &ids)
                .await
                .ok()?;
            let unauth = get_or_connect_unauth(&transport, &sess.unauth_ws).await;
            sess.send_queue
                .announce_group_change(&auth_ws, unauth.as_deref(), tid, None, &[])
                .await;
            events.on_data_changed();
            Some(tid)
        });
        Ok(created)
    }

    pub fn rename_group(&self, thread_id: i64, name: &str) {
        let Some(sess) = self.running_session() else {
            return;
        };
        let name = name.to_owned();
        let transport = Arc::clone(&self.transport);
        let events = Arc::clone(&self.events);
        self.runtime.spawn(async move {
            if let Some(auth_ws) = sess.receive_loop.active_connection().await
                && let Ok((signed, former)) = sess
                    .directory
                    .change_group_title(&auth_ws, thread_id, &name)
                    .await
            {
                let unauth = get_or_connect_unauth(&transport, &sess.unauth_ws).await;
                sess.send_queue
                    .announce_group_change(
                        &auth_ws,
                        unauth.as_deref(),
                        thread_id,
                        Some(signed),
                        &former,
                    )
                    .await;
                events.on_data_changed();
            }
        });
    }

    pub fn add_group_member(&self, thread_id: i64, contact_id: i64) {
        let Some(sess) = self.running_session() else {
            return;
        };
        let transport = Arc::clone(&self.transport);
        let events = Arc::clone(&self.events);
        self.runtime.spawn(async move {
            if let Some(auth_ws) = sess.receive_loop.active_connection().await
                && let Ok((signed, former)) = sess
                    .directory
                    .add_group_member(&auth_ws, thread_id, contact_id)
                    .await
            {
                let unauth = get_or_connect_unauth(&transport, &sess.unauth_ws).await;
                sess.send_queue
                    .announce_group_change(
                        &auth_ws,
                        unauth.as_deref(),
                        thread_id,
                        Some(signed),
                        &former,
                    )
                    .await;
                events.on_data_changed();
            }
        });
    }

    pub fn remove_group_member(&self, thread_id: i64, member_id: i64) {
        let Some(sess) = self.running_session() else {
            return;
        };
        let transport = Arc::clone(&self.transport);
        let events = Arc::clone(&self.events);
        self.runtime.spawn(async move {
            if let Some(auth_ws) = sess.receive_loop.active_connection().await
                && let Ok((signed, former)) = sess
                    .directory
                    .remove_group_member(&auth_ws, thread_id, member_id)
                    .await
            {
                let unauth = get_or_connect_unauth(&transport, &sess.unauth_ws).await;
                sess.send_queue
                    .announce_group_change(
                        &auth_ws,
                        unauth.as_deref(),
                        thread_id,
                        Some(signed),
                        &former,
                    )
                    .await;
                events.on_data_changed();
            }
        });
    }

    pub fn leave_group(&self, thread_id: i64) {
        let Some(sess) = self.running_session() else {
            return;
        };
        let transport = Arc::clone(&self.transport);
        let events = Arc::clone(&self.events);
        let labels = Arc::clone(&self.labels);
        self.runtime.spawn(async move {
            if let Some(auth_ws) = sess.receive_loop.active_connection().await
                && let Ok((signed, former)) = sess.directory.leave_group(&auth_ws, thread_id).await
            {
                let unauth = get_or_connect_unauth(&transport, &sess.unauth_ws).await;
                sess.send_queue
                    .announce_group_change(
                        &auth_ws,
                        unauth.as_deref(),
                        thread_id,
                        Some(signed),
                        &former,
                    )
                    .await;
                let _ = sess.processor.note(thread_id, &labels.get().left_group);
                events.on_data_changed();
            }
        });
    }

    // --- Linking & Primary Device Promotion ---

    pub fn start_linking(&self, device_name: &str) {
        let mut slot = self.link_task.lock().unwrap();
        if slot.as_ref().is_some_and(|h| !h.is_finished()) {
            return;
        }
        let transport = Arc::clone(&self.transport);
        let store = self.store.clone();
        let events = Arc::clone(&self.events);
        let name = device_name.to_owned();
        *slot = Some(self.runtime.spawn(async move {
            linking::link_secondary_device(&transport, &store, &name, |state| {
                events.on_link_state(state);
            })
            .await;
        }));
    }

    pub fn cancel_linking(&self) {
        if let Some(handle) = self.link_task.lock().unwrap().take() {
            handle.abort();
        }
    }

    /// Promotes this linked device to device 1 (primary). Returns `None` on success or `Some(reason)`.
    pub fn become_main_device(&self) -> Option<String> {
        let transport = Arc::clone(&self.transport);
        let store = self.store.clone();
        self.runtime
            .block_on(async move { registration::promote_to_primary(transport, &store).await })
            .err()
    }

    /// Lists other devices attached to this account, or `None` if disconnected / server error.
    pub fn linked_devices(&self) -> Option<Vec<linking::LinkedDeviceInfo>> {
        let sess = self.running_session()?;
        let store = self.store.clone();
        self.runtime.block_on(async move {
            let auth_ws = sess.receive_loop.active_connection().await?;
            linking::list_linked_devices(&auth_ws, &store).await.ok()
        })
    }

    /// Removes another device from this account (only allowed from device 1).
    pub fn remove_linked_device(&self, device_id: i32) -> bool {
        let Some(sess) = self.running_session() else {
            return false;
        };
        let store = self.store.clone();
        self.runtime.block_on(async move {
            let Some(auth_ws) = sess.receive_loop.active_connection().await else {
                return false;
            };
            linking::unlink_device(&auth_ws, &store, device_id)
                .await
                .unwrap_or(false)
        })
    }

    /// Inspects a scanned `sgnl://linkdevice` QR URI before linking.
    pub fn inspect_link_code(&self, qr_text: &str) -> linking::LinkCodeInfo {
        linking::inspect_link_code(qr_text)
    }

    /// Requests cancellation of an in-flight primary-side device link / history transfer.
    pub fn cancel_link_other_device(&self) {
        self.link_other_cancel.store(true, Ordering::SeqCst);
    }

    /// Links another device (such as Signal Desktop or another Still install) from this primary
    /// device using a scanned QR URI, optionally exporting and uploading message history.
    pub fn link_other_device(
        &self,
        qr_text: &str,
        transfer_history: bool,
    ) -> linking::LinkDeviceOutcome {
        let Some(sess) = self.running_session() else {
            return linking::LinkDeviceOutcome::NotConnected;
        };
        self.link_other_cancel.store(false, Ordering::SeqCst);
        let cancel = Arc::clone(&self.link_other_cancel);
        let transport = Arc::clone(&self.transport);
        let store = self.store.clone();
        let attachments = Arc::clone(&sess.attachments);
        let work_dir = self
            .attachments_dir
            .parent()
            .unwrap_or(&self.attachments_dir)
            .join("transfer_tmp");
        let events = Arc::clone(&self.events);
        let qr = qr_text.to_owned();
        self.runtime.block_on(async move {
            let Some(auth_ws) = sess.receive_loop.active_connection().await else {
                return linking::LinkDeviceOutcome::NotConnected;
            };
            let outcome = linking::link_other_device(
                &transport,
                &auth_ws,
                &store,
                &attachments,
                &work_dir,
                &qr,
                transfer_history,
                |status| events.on_link_transfer_status(status.map(ToOwned::to_owned)),
                || cancel.load(Ordering::SeqCst),
            )
            .await;
            events.on_link_transfer_status(None);
            if matches!(
                outcome,
                linking::LinkDeviceOutcome::Linked
                    | linking::LinkDeviceOutcome::LinkedWithoutHistory(_)
            ) {
                sess.send_queue.clear_no_linked_devices_cache();
            }
            outcome
        })
    }

    // --- RingRTC Calling Bridge ---

    pub fn call_peer_for_thread(&self, thread_id: i64) -> Result<Option<CallPeerInfo>> {
        let labels = self.labels.get();
        self.store
            .with_conn(|conn| {
                let dao = ChatDao::new(conn);
                let Some(thread) = dao.thread(thread_id)? else {
                    return Ok(None);
                };
                let Some(rid) = thread.recipient_id else {
                    return Ok(None);
                };
                let Some(rec) = dao.recipient(rid)? else {
                    return Ok(None);
                };
                let Some(aci) = rec.aci else {
                    return Ok(None);
                };
                let name = rec
                    .name
                    .or(rec.profile_name)
                    .or(rec.e164)
                    .unwrap_or_else(|| labels.unknown.clone());
                Ok(Some(CallPeerInfo {
                    aci,
                    thread_id,
                    name,
                    blocked: thread.blocked,
                }))
            })
            .map_err(Into::into)
    }

    pub fn call_peer_for_aci(&self, aci: &str) -> Result<Option<CallPeerInfo>> {
        let labels = self.labels.get();
        self.store
            .with_conn(|conn| {
                let dao = ChatDao::new(conn);
                let Some(rec) = dao.recipient_by_aci(aci)? else {
                    return Ok(None);
                };
                let Some(thread) = dao.thread_by_recipient(rec.id)? else {
                    return Ok(None);
                };
                // As in Signal, a call from someone whose message request is open does not ring;
                // it shows in the request as missed.
                let blocked = thread.blocked || dao.is_request(thread.id)?;
                let name = rec
                    .name
                    .or(rec.profile_name)
                    .or(rec.e164)
                    .unwrap_or_else(|| labels.unknown.clone());
                Ok(Some(CallPeerInfo {
                    aci: aci.to_owned(),
                    thread_id: thread.id,
                    name,
                    blocked,
                }))
            })
            .map_err(Into::into)
    }

    pub fn call_identity_keys(&self, remote_aci: &str) -> Result<Option<CallIdentityKeys>> {
        peer_call_keys(&self.store, remote_aci)
    }

    pub fn fetch_turn_servers(&self) -> Result<Vec<TurnServerInfo>> {
        let Some(sess) = self.running_session() else {
            return Err(CoreError::Signal(SignalError::Config("not connected")));
        };
        self.runtime.block_on(async move {
            let auth_ws = sess
                .receive_loop
                .active_connection()
                .await
                .ok_or(SignalError::Config("no active connection"))?;
            fetch_turn_servers(&auth_ws).await
        })
    }

    pub fn send_call_signaling(&self, remote_aci: &str, msg: OutgoingCallMessage) -> bool {
        let Some(sess) = self.running_session() else {
            return false;
        };
        let remote_aci = remote_aci.to_owned();
        let transport = Arc::clone(&self.transport);
        self.runtime.block_on(async move {
            let Some(auth_ws) = sess.receive_loop.active_connection().await else {
                return false;
            };
            let unauth = get_or_connect_unauth(&transport, &sess.unauth_ws).await;
            send_call_signaling(
                &sess.send_queue,
                &auth_ws,
                unauth.as_deref(),
                &remote_aci,
                msg,
            )
            .await
        })
    }

    // --- Group Voice Calls & Signal Call Links ---

    pub fn sfu_url() -> &'static str {
        SFU_URL
    }

    pub fn endorsement_public_key(&self) -> Result<Vec<u8>> {
        Ok(endorsement_public_key_bytes()?)
    }

    pub fn send_sfu_http_request(
        &self,
        url: &str,
        method: &str,
        headers: &[(String, String)],
        body: Option<&[u8]>,
    ) -> Result<CallingHttpReply> {
        let http_method: http::Method = method
            .parse()
            .map_err(|_| SignalError::Config("invalid SFU HTTP method"))?;
        let transport = Arc::clone(&self.transport);
        let url = url.to_owned();
        let headers = headers.to_vec();
        let body = body.map(|b| b.to_vec());
        self.runtime.block_on(async move {
            Ok(
                send_sfu_http_request(&transport, &url, http_method, &headers, body.as_deref())
                    .await?,
            )
        })
    }

    pub fn group_call_peer_for_thread(&self, thread_id: i64) -> Result<Option<GroupCallPeerInfo>> {
        group_call_peer_for_thread(&self.store, thread_id)
    }

    pub fn group_call_peer_for_group_id(
        &self,
        group_id: &[u8],
    ) -> Result<Option<GroupCallPeerInfo>> {
        group_call_peer_for_group_id(&self.store, group_id)
    }

    pub fn group_call_member_ciphers(&self, thread_id: i64) -> Result<Vec<GroupCallMemberCipher>> {
        group_call_member_ciphers(&self.store, thread_id)
    }

    pub fn group_call_membership_proof(&self, thread_id: i64) -> Result<Vec<u8>> {
        let Some(sess) = self.running_session() else {
            return Err(CoreError::Signal(SignalError::Config("not connected")));
        };
        self.runtime.block_on(async move {
            let auth_ws = sess
                .receive_loop
                .active_connection()
                .await
                .ok_or(SignalError::Config("no active connection"))?;
            sess.directory
                .group_membership_proof(&auth_ws, thread_id)
                .await
        })
    }

    pub fn send_call_opaque_to_group(
        &self,
        group_id: &[u8],
        opaque: Vec<u8>,
        urgent: bool,
        override_acis: &[String],
    ) -> bool {
        let Some(sess) = self.running_session() else {
            return false;
        };
        let group_id = group_id.to_vec();
        let override_acis = override_acis.to_vec();
        let transport = Arc::clone(&self.transport);
        self.runtime.block_on(async move {
            let Some(auth_ws) = sess.receive_loop.active_connection().await else {
                return false;
            };
            let unauth = get_or_connect_unauth(&transport, &sess.unauth_ws).await;
            sess.send_queue
                .send_call_message_to_group(
                    &auth_ws,
                    unauth.as_deref(),
                    &group_id,
                    opaque,
                    urgent,
                    &override_acis,
                )
                .await
        })
    }

    pub fn send_group_call_update(&self, thread_id: i64, era_id: Option<String>) {
        let Some(sess) = self.running_session() else {
            return;
        };
        let transport = Arc::clone(&self.transport);
        self.runtime.spawn(async move {
            if let Some(auth_ws) = sess.receive_loop.active_connection().await {
                let unauth = get_or_connect_unauth(&transport, &sess.unauth_ws).await;
                sess.send_queue
                    .send_group_call_update(&auth_ws, unauth.as_deref(), thread_id, era_id)
                    .await;
            }
        });
    }

    pub fn resolve_display_names(&self, acis: &[String]) -> Result<Vec<(String, String)>> {
        let labels = self.labels.get();
        resolve_display_names(&self.store, acis, &labels.you, &labels.unknown_contact)
    }

    pub fn call_link_auth_presentation(&self, root_key: &[u8]) -> Result<Vec<u8>> {
        let Some(sess) = self.running_session() else {
            return Err(CoreError::Signal(SignalError::Config("not connected")));
        };
        let root_key = root_key.to_vec();
        self.runtime.block_on(async move {
            let auth_ws = sess
                .receive_loop
                .active_connection()
                .await
                .ok_or(SignalError::Config("no active connection"))?;
            sess.directory
                .call_link_auth_presentation(&auth_ws, &root_key)
                .await
        })
    }

    pub fn create_call_link_auth(
        &self,
        room_id: &[u8],
        root_key: &[u8],
    ) -> Result<(Vec<u8>, Vec<u8>)> {
        let Some(sess) = self.running_session() else {
            return Err(CoreError::Signal(SignalError::Config("not connected")));
        };
        let room_id = room_id.to_vec();
        let root_key = root_key.to_vec();
        self.runtime.block_on(async move {
            let auth_ws = sess
                .receive_loop
                .active_connection()
                .await
                .ok_or(SignalError::Config("no active connection"))?;
            sess.directory
                .create_call_link_auth(&auth_ws, &room_id, &root_key)
                .await
        })
    }

    pub fn list_call_links(&self) -> Result<Vec<CallLinkRow>> {
        Ok(self
            .store
            .with_conn(|conn| CallLinkDao::new(conn).list_active())?)
    }

    pub fn get_call_link(&self, room_id: &str) -> Result<Option<CallLinkRow>> {
        Ok(self
            .store
            .with_conn(|conn| CallLinkDao::new(conn).get_by_room_id(room_id))?)
    }

    /// Saves or updates a call link locally. When `sync_to_storage` is true, pushes a delta
    /// `CallLinkRecord` write to Signal's Storage Service and notifies linked devices.
    pub fn save_call_link(&self, row: CallLinkRow, sync_to_storage: bool) -> Result<()> {
        self.store
            .with_conn(|conn| CallLinkDao::new(conn).upsert(&row))?;
        self.events.on_data_changed();

        if sync_to_storage && let Some(sess) = self.running_session() {
            let root_key = row.root_key.clone();
            let admin_passkey = row.admin_passkey.clone();
            let deleted_at_ms = if row.revoked {
                now_millis().max(1) as u64
            } else {
                0
            };
            self.runtime.spawn(async move {
                if let Some(auth_ws) = sess.receive_loop.active_connection().await {
                    match sess
                        .directory
                        .push_call_link_to_storage(
                            &auth_ws,
                            root_key.clone(),
                            admin_passkey.clone(),
                            deleted_at_ms,
                        )
                        .await
                    {
                        Ok(()) => {
                            let _ = sess.send_queue.send_storage_manifest_sync(&auth_ws).await;
                        }
                        Err(e) => log::warn!("CallLink storage service sync failed: {e}"),
                    }
                    if deleted_at_ms == 0 {
                        let _ = sess
                            .send_queue
                            .send_call_link_update_sync(&auth_ws, root_key, admin_passkey)
                            .await;
                    }
                }
            });
        }
        Ok(())
    }

    /// Updates locally cached SFU metadata (`name`, `require_approval`, `revoked`) for a call link.
    pub fn update_call_link_state(
        &self,
        room_id: &str,
        name: &str,
        require_approval: bool,
        revoked: bool,
    ) -> Result<()> {
        self.store.with_conn(|conn| {
            CallLinkDao::new(conn).update_state(room_id, name, require_approval, revoked)
        })?;
        self.events.on_data_changed();
        Ok(())
    }

    /// Marks a call link revoked locally, clears its admin passkey, writes the deletion tombstone
    /// (`deletedAtTimestampMs > 0`, empty `adminPasskey`) to Signal's Storage Service, and notifies
    /// linked devices.
    pub fn revoke_call_link(&self, room_id: &str) -> Result<()> {
        let root_key = self.store.transaction(|conn| {
            let dao = CallLinkDao::new(conn);
            let existing = dao.get_by_room_id(room_id)?;
            dao.mark_revoked(room_id)?;
            Ok(existing.map(|r| r.root_key))
        })?;
        self.events.on_data_changed();

        if let (Some(root_key), Some(sess)) = (root_key, self.running_session()) {
            let deleted_at_ms = now_millis().max(1) as u64;
            self.runtime.spawn(async move {
                if let Some(auth_ws) = sess.receive_loop.active_connection().await {
                    match sess
                        .directory
                        .push_call_link_to_storage(&auth_ws, root_key, None, deleted_at_ms)
                        .await
                    {
                        Ok(()) => {
                            let _ = sess.send_queue.send_storage_manifest_sync(&auth_ws).await;
                        }
                        Err(e) => log::warn!("CallLink revoke storage service sync failed: {e}"),
                    }
                }
            });
        }
        Ok(())
    }

    /// Triggers an immediate Storage Service pull (used when opening Call Links or on sync prompt).
    pub fn refresh_storage_now(&self) {
        let Some(sess) = self.running_session() else {
            return;
        };
        let events = Arc::clone(&self.events);
        self.runtime.spawn(async move {
            if let Some(auth_ws) = sess.receive_loop.active_connection().await
                && sess.directory.refresh_storage_force(&auth_ws).await.is_ok()
            {
                events.on_data_changed();
            }
        });
    }
}

/// Connects an unauthenticated Signal WebSocket via `libsignal-net` (BoringSSL hybrid PQ TLS 1.3),
/// inspects connection info, and disconnects cleanly. Used by the on-device `Spike` checks screen.
pub fn run_live_connect_check() -> Result<String> {
    let transport = SignalTransport::production()?;
    let rt = RuntimeBuilder::new_current_thread()
        .enable_all()
        .build()
        .map_err(|_| SignalError::Config("failed to create tokio runtime"))?;
    rt.block_on(async move {
        let (conn, _events) =
            tokio::time::timeout(Duration::from_secs(30), transport.connect_unauthenticated())
                .await
                .map_err(|_| SignalError::Transport("unauth connect timed out".into()))??;
        let info = format!("{:?}", conn.connection_info());
        let _ = tokio::time::timeout(Duration::from_secs(10), conn.disconnect()).await;
        Ok(format!("connected: {info}"))
    })
}

// --- Internal BridgeSink & Helpers ---

struct EngineBridgeSink {
    store: StillStore,
    transport: Arc<SignalTransport>,
    attachments_dir: PathBuf,
    events: Arc<dyn EngineEventSink>,
    labels: Arc<SharedLabels>,
    runtime_handle: tokio::runtime::Handle,
    session_slot: Arc<StdMutex<Option<Weak<RunningSession>>>>,
    legacy_db_pending_purge: Arc<StdMutex<Option<PathBuf>>>,
    last_prekey_check_ms: AtomicI64,
    prekey_loop_started: StdMutex<bool>,
}

impl EngineBridgeSink {
    fn session(&self) -> Option<Arc<RunningSession>> {
        self.session_slot
            .lock()
            .unwrap()
            .as_ref()
            .and_then(Weak::upgrade)
    }
}

impl EventSink for EngineBridgeSink {
    fn on_connection_state(&self, state: ConnectionState) {
        self.events.on_connection_state(state.label().to_owned());
        if state == ConnectionState::Connected {
            let legacy_slot = Arc::clone(&self.legacy_db_pending_purge);
            let store = self.store.clone();
            let att_dir = self.attachments_dir.clone();
            self.runtime_handle.spawn_blocking(move || {
                purge_legacy_db_slot(&legacy_slot);
                migrate_legacy_attachments(&store, &att_dir);
            });
            if let Some(sess) = self.session() {
                sess.send_notify.notify_one();
                // Wall-clock prekey check (survives Android Doze pausing monotonic timers).
                const PREKEY_CHECK_INTERVAL_MS: i64 = 12 * 3600 * 1000;
                let now = now_millis();
                let last = self.last_prekey_check_ms.load(Ordering::Relaxed);
                if last > 0 && now.saturating_sub(last) >= PREKEY_CHECK_INTERVAL_MS {
                    self.last_prekey_check_ms.store(now, Ordering::Relaxed);
                    let store = self.store.clone();
                    let sess = Arc::clone(&sess);
                    self.runtime_handle.spawn(async move {
                        if let Some(auth_ws) = sess.receive_loop.active_connection().await
                            && let Err(e) = PreKeyManager::new(store)
                                .refresh_if_necessary(&auth_ws)
                                .await
                        {
                            log::warn!("prekey refresh failed: {e}");
                        }
                    });
                }
            }
        } else if state == ConnectionState::Disconnected
            && let Some(sess) = self.session()
        {
            let unauth_slot = Arc::clone(&sess.unauth_ws);
            self.runtime_handle.spawn(async move {
                evict_unauth_ws(&unauth_slot).await;
            });
        }
    }

    fn on_caught_up(&self) {
        let Some(sess) = self.session() else {
            return;
        };
        let events = Arc::clone(&self.events);
        self.runtime_handle.spawn({
            let sess = Arc::clone(&sess);
            async move {
                if let Some(auth_ws) = sess.receive_loop.active_connection().await {
                    sess.directory.retry_pins_now();
                    let _ = sess
                        .directory
                        .request_contacts_if_due(&sess.send_queue, &auth_ws)
                        .await;
                    sess.directory.refresh(&sess.send_queue, &auth_ws).await;
                    sess.send_notify.notify_one();
                    events.on_data_changed();
                }
            }
        });

        let mut started = self.prekey_loop_started.lock().unwrap();
        if !*started {
            *started = true;
            self.last_prekey_check_ms
                .store(now_millis(), Ordering::Relaxed);
            let store = self.store.clone();
            let sess = Arc::clone(&sess);
            let mut rx = sess.stop_rx.clone();
            self.runtime_handle.spawn(async move {
                let manager = PreKeyManager::new(store);
                loop {
                    if *rx.borrow() {
                        break;
                    }
                    let wait = if let Some(auth_ws) = sess.receive_loop.active_connection().await {
                        if let Err(e) = manager.refresh_if_necessary(&auth_ws).await {
                            log::warn!("prekey refresh failed: {e}");
                            Duration::from_secs(300)
                        } else {
                            Duration::from_secs(12 * 3600)
                        }
                    } else {
                        Duration::from_secs(60)
                    };
                    tokio::select! {
                        _ = tokio::time::sleep(wait) => {}
                        _ = rx.changed() => break,
                    }
                }
            });
        }
    }

    fn on_new_message(&self, msg: NewMessage) {
        let labels = self.labels.get();
        self.events.on_data_changed();
        if let Ok(settings) = read_settings(&self.store)
            && let Ok(Some((thread, sender))) = self.store.with_conn(|conn| {
                let dao = ChatDao::new(conn);
                let Some(t) = dao.thread(msg.thread_id)? else {
                    return Ok(None);
                };
                if !notifies(&settings, t.muted, t.group_id.is_some()) {
                    return Ok(None);
                }
                let sender = dao
                    .last_sender_name(msg.thread_id)?
                    .unwrap_or_else(|| labels.unknown_contact.clone());
                Ok(Some((t, sender)))
            })
        {
            let is_group = thread.group_id.is_some();
            let title = if is_group {
                thread.title.unwrap_or_else(|| labels.unnamed_group.clone())
            } else {
                sender.clone()
            };
            self.events.on_new_message(MessageNotification {
                thread_id: msg.thread_id,
                title,
                sender,
                is_group,
                body: msg.body,
                time_ms: now_millis(),
                preview_mode: if is_group {
                    settings.group_preview
                } else {
                    settings.preview
                },
            });
        }

        if let Some(sess) = self.session() {
            let events = Arc::clone(&self.events);
            self.runtime_handle.spawn(async move {
                if let Some(auth_ws) = sess.receive_loop.active_connection().await {
                    sess.directory.refresh(&sess.send_queue, &auth_ws).await;
                    sess.send_notify.notify_one();
                    let _ = sess.attachments.fetch_new().await;
                    events.on_data_changed();
                }
            });
        }
    }

    fn on_read_elsewhere(&self, thread_id: i64) {
        if let Some(sess) = self.session() {
            sess.expiry_notify.notify_one();
        }
        self.events.on_read_elsewhere(thread_id);
        self.events.on_data_changed();
    }

    fn on_typing(&self, thread_id: i64, started: bool) {
        self.events.on_typing(thread_id, started);
    }

    fn on_undecryptable(&self, info: UndecryptableEnvelope) {
        let Some(sess) = self.session() else {
            return;
        };
        let transport = Arc::clone(&self.transport);
        self.runtime_handle.spawn(async move {
            if let Some(auth_ws) = sess.receive_loop.active_connection().await {
                let unauth = get_or_connect_unauth(&transport, &sess.unauth_ws).await;
                sess.send_queue
                    .request_resend(&auth_ws, unauth.as_deref(), &info)
                    .await;
            }
        });
    }

    fn on_delivered(&self, sender_aci: String, sent_at: i64) {
        let Some(sess) = self.session() else {
            return;
        };
        let transport = Arc::clone(&self.transport);
        self.runtime_handle.spawn(async move {
            if let Some(auth_ws) = sess.receive_loop.active_connection().await {
                let unauth = get_or_connect_unauth(&transport, &sess.unauth_ws).await;
                sess.send_queue
                    .send_delivered(&auth_ws, unauth.as_deref(), &sender_aci, sent_at)
                    .await;
            }
        });
    }

    fn on_call_signaling(&self, call: IncomingCallSignaling) {
        if let Ok(decoded) = decode_call_signaling(&call) {
            self.events.on_incoming_call(decoded);
        }
    }

    fn on_resend_request(
        &self,
        sender_aci: String,
        device_id: u32,
        decryption_error_proto: Vec<u8>,
    ) {
        let Some(sess) = self.session() else {
            return;
        };
        let transport = Arc::clone(&self.transport);
        self.runtime_handle.spawn(async move {
            if let Some(auth_ws) = sess.receive_loop.active_connection().await {
                let unauth = get_or_connect_unauth(&transport, &sess.unauth_ws).await;
                sess.send_queue
                    .answer_resend_request(
                        &auth_ws,
                        unauth.as_deref(),
                        &sender_aci,
                        device_id,
                        &decryption_error_proto,
                    )
                    .await;
            }
        });
    }

    fn on_contacts_sync(&self, attachment_pointer_proto: Vec<u8>) {
        let Some(sess) = self.session() else {
            return;
        };
        let events = Arc::clone(&self.events);
        self.runtime_handle.spawn(async move {
            if sess
                .directory
                .import_contacts_attachment(&attachment_pointer_proto)
                .await
                .is_ok()
            {
                events.on_data_changed();
            }
        });
    }

    fn on_storage_changed(&self) {
        let Some(sess) = self.session() else {
            return;
        };
        // Noted first: without a connection the next refresh picks it up.
        sess.directory.note_storage_changed();
        let events = Arc::clone(&self.events);
        self.runtime_handle.spawn(async move {
            if let Some(auth_ws) = sess.receive_loop.active_connection().await {
                sess.directory.refresh(&sess.send_queue, &auth_ws).await;
                events.on_data_changed();
            }
        });
    }

    fn on_messages_filed(&self) {
        self.events.on_data_changed();
        let Some(sess) = self.session() else {
            return;
        };
        sess.expiry_notify.notify_one();
        let store = self.store.clone();
        let events = Arc::clone(&self.events);
        self.runtime_handle.spawn(async move {
            if sess.attachments.fetch_new().await.unwrap_or(0) > 0 {
                events.on_data_changed();
            }
            // A message also ends "marked unread", which the account has to learn.
            let (has_unfetched_groups, has_pending_marks) = store
                .with_conn(|c| {
                    let dao = ChatDao::new(c);
                    Ok((
                        !dao.groups_never_fetched()?.is_empty(),
                        !dao.pending_flags()?.is_empty(),
                    ))
                })
                .unwrap_or((false, false));
            if has_pending_marks {
                sess.directory.retry_pins_now();
            }
            if (has_unfetched_groups || has_pending_marks)
                && let Some(auth_ws) = sess.receive_loop.active_connection().await
            {
                sess.directory.refresh(&sess.send_queue, &auth_ws).await;
                sess.send_notify.notify_one();
                events.on_data_changed();
            }
        });
    }

    fn on_group_call_update(&self, thread_id: i64, era_id: Option<String>) {
        self.events.on_group_call_update(thread_id, era_id);
    }

    fn on_storage_manifest_changed(&self) {
        let Some(sess) = self.session() else {
            return;
        };
        let events = Arc::clone(&self.events);
        self.runtime_handle.spawn(async move {
            if let Some(auth_ws) = sess.receive_loop.active_connection().await
                && sess.directory.refresh_storage_force(&auth_ws).await.is_ok()
            {
                events.on_data_changed();
            }
        });
    }
}

async fn evict_unauth_ws(slot: &Arc<AsyncMutex<Option<Arc<ChatConnection>>>>) {
    let conn = slot.lock().await.take();
    if let Some(conn) = conn {
        conn.disconnect().await;
    }
}

async fn get_or_connect_unauth(
    transport: &SignalTransport,
    slot: &Arc<AsyncMutex<Option<Arc<ChatConnection>>>>,
) -> Option<Arc<ChatConnection>> {
    let mut guard = slot.lock().await;
    if let Some(existing) = guard.as_ref() {
        return Some(Arc::clone(existing));
    }
    match tokio::time::timeout(Duration::from_secs(15), transport.connect_unauthenticated()).await {
        Ok(Ok((conn, mut events))) => {
            let conn = Arc::new(conn);
            *guard = Some(Arc::clone(&conn));
            let watched = Arc::clone(&conn);
            let slot_clone = Arc::clone(slot);
            tokio::spawn(async move {
                while let Some(evt) = events.recv().await {
                    if matches!(evt, ServerEvent::Stopped(_)) {
                        break;
                    }
                }
                let mut g = slot_clone.lock().await;
                if g.as_ref().is_some_and(|c| Arc::ptr_eq(c, &watched)) {
                    *g = None;
                }
            });
            Some(conn)
        }
        _ => None,
    }
}

fn decode_call_signaling(call: &IncomingCallSignaling) -> Result<DecodedCallSignaling> {
    let msg = CallMessage::decode(call.call_message_proto.as_slice()).map_err(SignalError::from)?;
    let offer = msg.offer.and_then(|o| {
        Some(DecodedCallOffer {
            call_id: o.id? as i64,
            video: o.r#type == Some(call_message::offer::Type::OfferVideoCall as i32),
            opaque: o.opaque?,
        })
    });
    let answer = msg.answer.and_then(|a| {
        Some(DecodedCallAnswer {
            call_id: a.id? as i64,
            opaque: a.opaque?,
        })
    });
    let ice_updates = msg
        .ice_update
        .into_iter()
        .filter_map(|u| {
            Some(DecodedCallIceUpdate {
                call_id: u.id? as i64,
                opaque: u.opaque?,
            })
        })
        .collect();
    let hangup = msg.hangup.and_then(|h| {
        let kind = match h.r#type {
            Some(x) if x == call_message::hangup::Type::HangupAccepted as i32 => {
                CallHangupKind::Accepted
            }
            Some(x) if x == call_message::hangup::Type::HangupDeclined as i32 => {
                CallHangupKind::Declined
            }
            Some(x) if x == call_message::hangup::Type::HangupBusy as i32 => CallHangupKind::Busy,
            Some(x) if x == call_message::hangup::Type::HangupNeedPermission as i32 => {
                CallHangupKind::NeedPermission
            }
            _ => CallHangupKind::Normal,
        };
        Some(DecodedCallHangup {
            call_id: h.id? as i64,
            kind,
            device_id: h.device_id.unwrap_or(0) as i32,
        })
    });
    let busy_call_id = msg.busy.and_then(|b| b.id).map(|id| id as i64);
    let opaque = msg.opaque.and_then(|o| o.data);

    Ok(DecodedCallSignaling {
        sender_aci: call.sender_aci.clone(),
        sender_device_id: call.sender_device_id as i32,
        age_seconds: call.age_seconds as i64,
        offer,
        answer,
        ice_updates,
        hangup,
        busy_call_id,
        opaque,
    })
}

/// The settings. Those of groups and of group calls that were never saved on their own follow
/// what was in force up to 0.9.0: groups were quiet too with the messages off, looked like any
/// other message, and there was one switch for all calls, which always showed who calls.
fn read_settings(store: &StillStore) -> Result<AppSettings> {
    store
        .with_conn(|conn| {
            let acct = AccountDao::new(conn);
            let rr = acct
                .get_string(keys::SETTING_READ_RECEIPTS)?
                .or(acct.get_string(keys::READ_RECEIPTS)?)
                .as_deref()
                == Some("true");
            let typing = acct.get_string(keys::SETTING_TYPING)?.as_deref() != Some("false");
            let notifications = acct.get_string(SETTING_NOTIFICATIONS)?.as_deref() != Some("false");
            let preview = |key: &str, least: i32, unset: i32| -> still_store::Result<i32> {
                Ok(acct.get_i64(key)?.map_or(unset, |p| {
                    p.clamp(least as i64, PREVIEW_NOTHING as i64) as i32
                }))
            };
            let message_preview = preview(SETTING_PREVIEW, PREVIEW_ALL, PREVIEW_ALL)?;
            let group_preview = preview(SETTING_GROUP_PREVIEW, PREVIEW_ALL, message_preview)?;
            let call_preview = preview(SETTING_CALL_PREVIEW, PREVIEW_NAME, PREVIEW_NAME)?;
            let group_call_preview =
                preview(SETTING_GROUP_CALL_PREVIEW, PREVIEW_NAME, PREVIEW_NAME)?;
            let enter_sends = acct.get_string(SETTING_ENTER_SENDS)?.as_deref() == Some("true");
            let large_text = acct.get_string(SETTING_LARGE_TEXT)?.as_deref() == Some("true");
            let group_notifications = match acct.get_string(SETTING_GROUP_MESSAGES)? {
                Some(on) => on != "false",
                None => {
                    notifications
                        && acct.get_string(SETTING_GROUP_NOTIFICATIONS)?.as_deref() != Some("false")
                }
            };
            let call_notifications =
                acct.get_string(SETTING_CALL_NOTIFICATIONS)?.as_deref() != Some("false");
            let group_call_notifications = match acct.get_string(SETTING_GROUP_CALLS)? {
                Some(on) => on != "false",
                None => call_notifications,
            };
            let block_unknown =
                acct.get_string(keys::SETTING_BLOCK_UNKNOWN)?.as_deref() == Some("true");
            Ok(AppSettings {
                read_receipts: rr,
                typing_indicators: typing,
                notifications,
                preview: message_preview,
                enter_sends,
                large_text,
                group_notifications,
                group_preview,
                call_notifications,
                call_preview,
                group_call_notifications,
                group_call_preview,
                block_unknown,
            })
        })
        .map_err(Into::into)
}

fn map_poll(poll: &PollRow) -> ChatPoll {
    let own = poll.own_vote();
    ChatPoll {
        allow_multiple: poll.allow_multiple,
        ended: poll.ended,
        options: poll
            .options
            .iter()
            .zip(0u32..)
            .map(|(text, position)| ChatPollOption {
                text: text.clone(),
                votes: poll
                    .votes
                    .iter()
                    .filter(|v| v.positions.contains(&position))
                    .count() as i32,
                chosen: own.is_some_and(|v| v.positions.contains(&position)),
            })
            .collect(),
    }
}

fn map_thread_summary(
    row: ThreadListRow,
    self_aci: Option<&str>,
    labels: &Labels,
) -> ThreadSummary {
    let is_self = row.aci.is_some() && row.aci.as_deref() == self_aci;
    let is_group = row.group_id.is_some();
    let title = if is_group {
        row.title.unwrap_or_else(|| labels.unnamed_group.clone())
    } else if is_self {
        labels.note_to_self.clone()
    } else {
        row.name
            .or(row.e164)
            .unwrap_or_else(|| labels.unknown_contact.clone())
    };
    // In a group, as in Signal, the newest message is shown with who wrote it.
    let snippet = row.snippet.unwrap_or_default();
    let snippet = match row.last_sender.as_deref() {
        Some(who) if is_group && !snippet.is_empty() => {
            let who = if who.is_empty() {
                labels.you.as_str()
            } else {
                first_name(who)
            };
            format!("{who}: {snippet}")
        }
        _ => snippet,
    };
    ThreadSummary {
        id: row.id,
        title,
        snippet,
        time: row.last_message_at,
        unread: row.unread,
        is_group,
        is_self,
        expire_timer: row.expire_timer,
        can_edit: row.can_edit,
        muted: row.muted,
        pinned: row.pinned,
        blocked: row.blocked,
        archived: row.archived,
        request: row.request,
    }
}

/// The first word of a name, as a group's conversation list shows who wrote ("Ada: …"); a number
/// stays whole.
fn first_name(name: &str) -> &str {
    let name = name.trim();
    if name.starts_with('+') {
        return name;
    }
    name.split_whitespace().next().unwrap_or(name)
}

fn purge_legacy_db_slot(slot: &StdMutex<Option<PathBuf>>) {
    let Some(legacy) = slot.lock().unwrap().take() else {
        return;
    };
    if legacy.exists() {
        let _ = std::fs::remove_file(&legacy);
        let _ = std::fs::remove_file(format!("{}-wal", legacy.display()));
        let _ = std::fs::remove_file(format!("{}-shm", legacy.display()));
        let _ = std::fs::remove_file(format!("{}-journal", legacy.display()));
        log::info!("Purged legacy plaintext database after live Signal authentication");
    }
}

fn migrate_legacy_attachments(store: &StillStore, attachments_dir: &Path) {
    let Ok(rows) = store.with_conn(|c| ChatDao::new(c).non_vault_attachments()) else {
        return;
    };
    if rows.is_empty() {
        return;
    }
    let vault = store.attachment_vault();
    let mut migrated = 0usize;
    for row in rows {
        let Some(old_path_str) = row.local_path.as_deref() else {
            continue;
        };
        let old_path = Path::new(old_path_str);
        if !old_path.exists() {
            continue;
        }
        let new_path = attachments_dir.join(format!("mig-{}.stla", row.id));
        if vault.encrypt_file(old_path, &new_path).is_ok() {
            let new_str = new_path.to_string_lossy().into_owned();
            if store
                .with_conn(|c| ChatDao::new(c).set_attachment_path(row.id, &new_str))
                .is_ok()
            {
                let _ = std::fs::remove_file(old_path);
                migrated += 1;
            } else {
                let _ = std::fs::remove_file(&new_path);
            }
        }
    }
    if migrated > 0 {
        log::info!("Encrypted {migrated} legacy plaintext attachments into AttachmentVault");
    }
}

#[cfg(test)]
mod tests {

    #[test]
    fn each_switch_quiets_only_its_own() {
        let mut settings = AppSettings::default();
        assert!(notifies(&settings, false, true));
        settings.group_notifications = false;
        assert!(!notifies(&settings, false, true));
        assert!(notifies(&settings, false, false));
        assert!(!notifies(&settings, true, false));
        settings.notifications = false;
        assert!(!notifies(&settings, false, false));
        settings.group_notifications = true;
        assert!(notifies(&settings, false, true));
        assert!(!notifies(&settings, true, true));
    }

    #[test]
    fn settings_of_an_older_version_stay_in_force() {
        let suffix: u64 = rand::Rng::random(&mut rand::rng());
        let dir = std::env::temp_dir().join(format!("still-settings-test-{suffix}"));
        std::fs::create_dir_all(&dir).unwrap();
        let store = StillStore::open(dir.join("db"), &[7; 32]).unwrap();
        let put = |key: &str, value: &str| {
            store
                .with_conn(|c| AccountDao::new(c).put_str(key, value))
                .unwrap()
        };
        assert_eq!(
            read_settings(&store).unwrap(),
            AppSettings {
                read_receipts: false,
                ..AppSettings::default()
            }
        );

        // Messages off used to mean groups too, and calls off every call.
        put("setting.notifications", "false");
        put("setting.call_notifications", "false");
        store
            .with_conn(|c| AccountDao::new(c).put_i64("setting.preview", 2))
            .unwrap();
        let old = read_settings(&store).unwrap();
        assert!(!old.notifications && !old.group_notifications);
        assert!(!old.call_notifications && !old.group_call_notifications);
        assert_eq!((old.preview, old.group_preview), (2, 2));
        // A call has always shown who calls.
        assert_eq!((old.call_preview, old.group_call_preview), (1, 1));

        // Only groups off.
        put("setting.notifications", "true");
        put("setting.group_notifications", "false");
        let old = read_settings(&store).unwrap();
        assert!(old.notifications && !old.group_notifications);

        // Once saved on its own, a switch no longer follows another.
        put("setting.group_messages", "true");
        put("setting.group_calls", "true");
        put("setting.notifications", "false");
        let new = read_settings(&store).unwrap();
        assert!(!new.notifications && new.group_notifications);
        assert!(!new.call_notifications && new.group_call_notifications);
        drop(store);
        let _ = std::fs::remove_dir_all(&dir);
    }
    use super::*;

    #[test]
    fn a_group_shows_the_first_name_of_who_wrote() {
        assert_eq!(first_name("Alice Smith"), "Alice");
        assert_eq!(first_name("  Bob "), "Bob");
        assert_eq!(first_name("+49 151 2345678"), "+49 151 2345678");
    }
    use std::sync::atomic::{AtomicUsize, Ordering};

    use base64::Engine as _;
    use base64::engine::general_purpose::STANDARD as BASE64;
    use libsignal_core::Aci;
    use libsignal_protocol::IdentityKeyPair;
    use still_store::chats::PollVoteRow;
    use still_store::schema::ensure_schema;

    use crate::platform::DesktopPower;

    struct CountingSink {
        data_changes: AtomicUsize,
    }

    impl EngineEventSink for CountingSink {
        fn on_data_changed(&self) {
            self.data_changes.fetch_add(1, Ordering::Relaxed);
        }
    }

    #[test]
    fn engine_migrates_legacy_room_v12_db_and_attachments_and_serves_full_api() {
        let mut rng = rand::rng();
        let suffix: u64 = rand::Rng::random(&mut rng);
        let dir = std::env::temp_dir().join(format!("still-engine-test-{suffix}"));
        std::fs::create_dir_all(&dir).unwrap();
        let legacy_db = dir.join("still.db");
        let enc_db = dir.join("still-pq.db");
        let att_dir = dir.join("attachments");
        std::fs::create_dir_all(&att_dir).unwrap();
        let legacy_att = att_dir.join("legacy-photo.jpg");
        std::fs::write(&legacy_att, b"JPEG_PLAINTEXT_BYTES").unwrap();

        let self_aci = Aci::from_uuid_bytes([0x11; 16]);
        let peer_aci = Aci::from_uuid_bytes([0x22; 16]);
        let self_id = IdentityKeyPair::generate(&mut rng);
        let peer_id = IdentityKeyPair::generate(&mut rng);

        // Seed a realistic plaintext Room v12 SQLite DB (exactly as Android Room creates it).
        {
            let conn = rusqlite::Connection::open(&legacy_db).unwrap();
            ensure_schema(&conn).unwrap();
            conn.execute(
                "INSERT INTO key_value (`key`, value) VALUES (?1, ?2)",
                rusqlite::params![keys::ACI, self_aci.service_id_string()],
            )
            .unwrap();
            conn.execute(
                "INSERT INTO key_value (`key`, value) VALUES (?1, ?2)",
                rusqlite::params![keys::NUMBER, "+15550001111"],
            )
            .unwrap();
            conn.execute(
                "INSERT INTO key_value (`key`, value) VALUES (?1, ?2)",
                rusqlite::params![keys::DEVICE_ID, "1"],
            )
            .unwrap();
            conn.execute(
                "INSERT INTO key_value (`key`, value) VALUES (?1, ?2)",
                rusqlite::params![
                    keys::ACI_IDENTITY_PUBLIC,
                    BASE64.encode(self_id.identity_key().serialize())
                ],
            )
            .unwrap();
            conn.execute(
                "INSERT INTO key_value (`key`, value) VALUES (?1, ?2)",
                rusqlite::params![
                    keys::ACI_IDENTITY_PRIVATE,
                    BASE64.encode(self_id.private_key().serialize())
                ],
            )
            .unwrap();
            conn.execute(
                "INSERT INTO identity (account, address, identityKey, addedAt, trust) VALUES (0, ?1, ?2, 100, 0)",
                rusqlite::params![
                    peer_aci.service_id_string(),
                    peer_id.identity_key().serialize().as_ref()
                ],
            )
            .unwrap();
            conn.execute(
                "INSERT INTO recipient (aci, e164, name, profileFetchedAt, expireTimerVersion) VALUES (?1, '+15550002222', 'Ada Lovelace', 0, 0)",
                rusqlite::params![peer_aci.service_id_string()],
            )
            .unwrap();
            let rid = conn.last_insert_rowid();
            conn.execute(
                "INSERT INTO thread (recipientId, lastMessageAt, snippet, unread, expireTimer, groupRevision, canEdit, muted, pinned, blocked, archived)
                 VALUES (?1, 1700000000000, 'Hello Ada', 1, 0, -1, 0, 0, 1, 0, 0)",
                [rid],
            )
            .unwrap();
            let tid = conn.last_insert_rowid();
            conn.execute(
                "INSERT INTO message (threadId, senderId, sentAt, receivedAt, body, attachmentCount, status, expiresIn, unread, edited, kind)
                 VALUES (?1, ?2, 1700000000000, 1700000000000, 'Hello Ada', 1, 1, 0, 1, 0, 0)",
                rusqlite::params![tid, rid],
            )
            .unwrap();
            let mid = conn.last_insert_rowid();
            conn.execute(
                "INSERT INTO attachment (messageId, contentType, fileName, size, voiceNote, localPath)
                 VALUES (?1, 'image/jpeg', 'pic.jpg', 20, 0, ?2)",
                rusqlite::params![mid, legacy_att.to_string_lossy().as_ref()],
            )
            .unwrap();
        }
        assert!(is_plaintext_sqlite(&legacy_db));

        let sink = Arc::new(CountingSink {
            data_changes: AtomicUsize::new(0),
        });
        let key = [0xABu8; 32];
        let engine = StillEngine::open_or_migrate(
            &enc_db,
            Some(&legacy_db),
            &att_dir,
            &key,
            Arc::new(DesktopPower),
            sink.clone(),
        )
        .expect("open_or_migrate");

        // Legacy plaintext DB is retained until live Signal auth (`purge_legacy_plaintext`),
        // while legacy plaintext attachment is immediately vaulted and removed.
        assert!(legacy_db.exists());
        engine.purge_legacy_plaintext();
        assert!(!legacy_db.exists());
        assert!(!legacy_att.exists());
        assert!(enc_db.exists());
        assert!(!is_plaintext_sqlite(&enc_db));

        let acct = engine.account_info().unwrap().expect("linked account");
        assert_eq!(acct.number.as_deref(), Some("+15550001111"));
        assert_eq!(acct.device_id, 1);

        let threads = engine.threads(false).unwrap();
        assert_eq!(threads.len(), 1);
        assert_eq!(threads[0].title, "Ada Lovelace");
        assert!(threads[0].pinned);
        assert_eq!(threads[0].unread, 1);
        let tid = threads[0].id;

        // Legacy attachment was re-encrypted into .stla and decrypts cleanly back to original bytes.
        let msgs = engine.messages(tid, 60).unwrap();
        assert_eq!(msgs.len(), 1);
        assert_eq!(msgs[0].attachments.len(), 1);
        let enc_att_path = msgs[0].attachments[0].path.as_deref().unwrap();
        assert!(enc_att_path.ends_with(".stla"));
        assert_ne!(
            std::fs::read(enc_att_path).unwrap(),
            b"JPEG_PLAINTEXT_BYTES"
        );
        assert_eq!(
            engine.read_attachment_bytes(enc_att_path).unwrap(),
            b"JPEG_PLAINTEXT_BYTES"
        );

        // Safety number (60 digits) computed via libsignal-protocol.
        let sn = engine.safety_number(tid).unwrap().expect("safety number");
        assert_eq!(sn.len(), 60);
        assert!(sn.chars().all(|c| c.is_ascii_digit()));

        // Search, settings, send_text, send_file (encrypts & deletes source), mark_read, archive.
        assert_eq!(engine.search("Ada").unwrap().len(), 1);
        let mut settings = engine.settings().unwrap();
        settings.large_text = true;
        settings.preview = 2;
        settings.group_notifications = false;
        settings.group_preview = 1;
        settings.call_notifications = false;
        settings.group_call_preview = 2;
        engine.update_settings(settings.clone()).unwrap();
        assert_eq!(engine.settings().unwrap(), settings);

        engine.send_text(tid, "Reply text", None).unwrap();
        let tmp_send = dir.join("picked.txt");
        std::fs::write(&tmp_send, b"SECRET_DOC").unwrap();
        engine
            .send_file(
                tid,
                tmp_send.to_str().unwrap(),
                "text/plain",
                Some("note.txt"),
                false,
            )
            .unwrap();
        assert!(
            !tmp_send.exists(),
            "plaintext source file must be removed after vaulting"
        );

        let msgs_after = engine.messages(tid, 60).unwrap();
        assert_eq!(msgs_after.len(), 3);
        let sent_file_path = msgs_after[2].attachments[0].path.as_deref().unwrap();
        assert!(sent_file_path.ends_with(".stla"));
        assert_eq!(
            engine.read_attachment_bytes(sent_file_path).unwrap(),
            b"SECRET_DOC"
        );

        // Forwarding copies the text and the file, each file into a vault file of its own.
        let skipped = engine
            .forward(&[msgs_after[2].id, msgs_after[1].id], &[tid])
            .unwrap();
        assert_eq!(skipped, 0);
        let forwarded = engine.messages(tid, 60).unwrap();
        assert_eq!(forwarded.len(), 5);
        assert_eq!(forwarded[3].body, "Reply text");
        let copy_path = forwarded[4].attachments[0].path.as_deref().unwrap();
        assert_ne!(copy_path, sent_file_path);
        assert_eq!(
            engine.read_attachment_bytes(copy_path).unwrap(),
            b"SECRET_DOC"
        );

        engine.mark_read(tid).unwrap();
        assert_eq!(engine.thread(tid).unwrap().unwrap().unread, 0);
        engine.set_archived(tid, true).unwrap();
        assert_eq!(engine.archived_count().unwrap(), 1);
        assert!(sink.data_changes.load(Ordering::Relaxed) >= 3);

        // A poll lists who chose each option, this account as "You".
        let poll_msg = msgs[0].id;
        engine
            .store
            .with_conn(|c| {
                let ada: i64 = c.query_row(
                    "SELECT id FROM recipient WHERE name = 'Ada Lovelace'",
                    [],
                    |r| r.get(0),
                )?;
                let dao = ChatDao::new(c);
                dao.insert_poll(&PollRow {
                    message_id: poll_msg,
                    question: "Tea?".into(),
                    allow_multiple: true,
                    ended: false,
                    options: vec!["Yes".into(), "No".into(), "Later".into()],
                    votes: vec![
                        PollVoteRow {
                            voter_id: ada,
                            vote_count: 1,
                            positions: vec![0, 2],
                        },
                        PollVoteRow {
                            voter_id: 0,
                            vote_count: 1,
                            positions: vec![0],
                        },
                    ],
                })
            })
            .unwrap();
        assert_eq!(
            engine.poll_voters(poll_msg).unwrap(),
            vec![
                vec!["Ada Lovelace".to_owned(), "You".to_owned()],
                vec![],
                vec!["Ada Lovelace".to_owned()],
            ]
        );
        assert!(engine.poll_voters(msgs_after[2].id).unwrap().is_empty());

        engine.shutdown();
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn group_call_signaling_ciphers_and_call_link_storage_sync_work_end_to_end() {
        let mut rng = rand::rng();
        let suffix: u64 = rand::Rng::random(&mut rng);
        let dir = std::env::temp_dir().join(format!("still-group-call-test-{suffix}"));
        std::fs::create_dir_all(&dir).unwrap();
        let db_path = dir.join("still-pq.db");
        let att_dir = dir.join("attachments");
        let key = [0x55u8; 32];

        let sink = Arc::new(CountingSink {
            data_changes: AtomicUsize::new(0),
        });
        let engine = StillEngine::open_or_migrate(
            &db_path,
            None,
            &att_dir,
            &key,
            Arc::new(DesktopPower),
            sink,
        )
        .unwrap();

        let self_aci = Aci::from_uuid_bytes([0x11; 16]);
        let alice_aci = Aci::from_uuid_bytes([0x22; 16]);
        let group_mk = [0x77u8; 32];
        let gid_b64 = still_signal::directory::group_id_b64_from_master_key(group_mk);
        let gid_bytes = BASE64.decode(&gid_b64).unwrap();

        let tid = engine
            .store
            .transaction(|conn| {
                AccountDao::new(conn).put_str(keys::ACI, &self_aci.service_id_string())?;
                let dao = ChatDao::new(conn);
                let rid = dao.insert_recipient(&still_store::chats::RecipientRow {
                    id: 0,
                    aci: Some(alice_aci.service_id_string()),
                    pni: None,
                    e164: None,
                    name: Some("Alice".into()),
                    profile_key: None,
                    profile_name: None,
                    profile_fetched_at: 0,
                    expire_timer_version: 0,
                })?;
                let tid = dao.insert_thread(&still_store::chats::ThreadRow {
                    id: 0,
                    recipient_id: None,
                    group_id: Some(gid_b64.clone()),
                    group_master_key: Some(group_mk.to_vec()),
                    title: Some("Hikers".into()),
                    last_message_at: 0,
                    snippet: None,
                    unread: 0,
                    expire_timer: 0,
                    group_revision: 1,
                    can_edit: true,
                    muted: false,
                    pinned: false,
                    blocked: false,
                    archived: false,
                })?;
                dao.set_group_members(tid, &[rid])?;
                Ok(tid)
            })
            .unwrap();

        // Group call peer lookup by thread_id and raw group_id bytes.
        let peer_by_tid = engine.group_call_peer_for_thread(tid).unwrap().unwrap();
        assert_eq!(peer_by_tid.name, "Hikers");
        assert_eq!(peer_by_tid.group_id, gid_bytes);
        let peer_by_gid = engine
            .group_call_peer_for_group_id(&gid_bytes)
            .unwrap()
            .unwrap();
        assert_eq!(peer_by_gid.thread_id, tid);

        // Member ciphers include both Alice and Self.
        let ciphers = engine.group_call_member_ciphers(tid).unwrap();
        assert_eq!(ciphers.len(), 2);

        // Display name resolution maps Alice -> "Alice" and self -> "You".
        let names = engine
            .resolve_display_names(&[alice_aci.service_id_string(), self_aci.service_id_string()])
            .unwrap();
        assert_eq!(names[0].1, "Alice");
        assert_eq!(names[1].1, "You");

        // Opaque CallMessage round-trip through decode_call_signaling.
        let opaque_proto = OutgoingCallMessage::Opaque {
            data: vec![0xDE, 0xAD, 0xBE, 0xEF],
            urgent: true,
        }
        .into_proto();
        let decoded = decode_call_signaling(&IncomingCallSignaling {
            sender_aci: alice_aci.service_id_string(),
            sender_device_id: 2,
            call_message_proto: opaque_proto.encode_to_vec(),
            age_seconds: 3,
        })
        .unwrap();
        assert_eq!(
            decoded.opaque.as_deref(),
            Some(&[0xDE, 0xAD, 0xBE, 0xEF][..])
        );

        // Storage Service CallLinkRecord import + invalid record rejection.
        let valid_rk = vec![0x12u8; 16];
        let invalid_rk = vec![0x34u8; 16];
        let records = vec![
            still_signal::proto::signalservice::StorageRecord {
                record: Some(
                    still_signal::proto::signalservice::storage_record::Record::CallLink(
                        still_signal::proto::signalservice::CallLinkRecord {
                            root_key: valid_rk.clone(),
                            admin_passkey: vec![0xAA; 16],
                            deleted_at_timestamp_ms: 0,
                        },
                    ),
                ),
            },
            still_signal::proto::signalservice::StorageRecord {
                record: Some(
                    still_signal::proto::signalservice::storage_record::Record::CallLink(
                        still_signal::proto::signalservice::CallLinkRecord {
                            root_key: invalid_rk,
                            admin_passkey: vec![0xBB; 16],
                            deleted_at_timestamp_ms: 999, // invalid: deleted + non-empty adminPasskey
                        },
                    ),
                ),
            },
        ];
        crate::directory::apply_storage_records(&engine.store, &records, 5).unwrap();
        let links = engine.list_call_links().unwrap();
        assert_eq!(links.len(), 1);
        assert_eq!(links[0].root_key, valid_rk);
        assert_eq!(links[0].admin_passkey.as_deref(), Some(&[0xAA; 16][..]));

        // Revoking removes it from active list.
        engine.revoke_call_link(&links[0].room_id).unwrap();
        assert!(engine.list_call_links().unwrap().is_empty());

        engine.shutdown();
        let _ = std::fs::remove_dir_all(&dir);
    }
}
