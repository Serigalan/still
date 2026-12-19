//! Decrypted Signal content processor -> Still encrypted SQLite database.
//!
//! Full Rust port of Kotlin `EnvelopeProcessor.kt`:
//! - Incoming `DataMessage`, `EditMessage`, `CallMessage` (offer event), `SyncMessage` (sent + read),
//!   `ReceiptMessage` (delivery + read ticks)
//! - Reactions, delete-for-everyone, polls (create, vote, end), mentions (`@name`), text styles,
//!   link previews, shared contacts, view-once media, placeholders (stickers, payments, badges),
//!   receipts per recipient, disappearing timers, group stale marks
//! - Local outgoing / edit / delete / clear / timeline event helpers + orphan attachment file cleanup.

use std::sync::Arc;
use std::time::{SystemTime, UNIX_EPOCH};

use base64::Engine as _;
use base64::engine::general_purpose::STANDARD as BASE64;
use prost::Message as _;
use still_signal::calling::call_link_room_id_b64;
use still_signal::cipher::parse_service_id;
use still_signal::directory::group_id_b64_from_master_key;
use still_signal::proto::signalservice::{
    Content, DataMessage, EditMessage, GroupContextV2, ReceiptMessage, call_message, content,
    receipt_message, sync_message,
};
use still_store::StillStore;
use still_store::call_links::CallLinkDao;
use still_store::chats::{
    AttachmentRow, ChatDao, LinkPreviewRow, MESSAGE_KIND_EVENT, MESSAGE_KIND_NORMAL,
    MESSAGE_STATUS_DELIVERED, MESSAGE_STATUS_READ, MESSAGE_STATUS_SENDING, MESSAGE_STATUS_SENT,
    MessageRow, PollRow, PollVoteRow, RecipientRow, SharedContactRow, ThreadRow,
};

use crate::Result;
use crate::formatting::{self, MentionAt, StyleAt, StyleSpan, TextStyle};
use crate::labels::{Labels, SharedLabels, fill};
use crate::platform::{EventSink, NewMessage};

const VOICE_FLAG: u32 = 1;
const FLAG_TIMER_UPDATE: u32 = 2;

fn now_millis() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as i64)
        .unwrap_or(0)
}

pub struct EnvelopeProcessor {
    store: StillStore,
    self_aci: String,
    events: Arc<dyn EventSink>,
    labels: Arc<SharedLabels>,
}

impl EnvelopeProcessor {
    pub fn new(
        store: StillStore,
        self_aci: String,
        events: Arc<dyn EventSink>,
        labels: Arc<SharedLabels>,
    ) -> Self {
        Self {
            store,
            self_aci,
            events,
            labels,
        }
    }

    /// Files one decrypted [`Content`] into the encrypted DB inside a single atomic transaction.
    pub fn process(
        &self,
        content: &Content,
        sender_aci: &str,
        sender_e164: Option<&str>,
    ) -> Result<Option<NewMessage>> {
        self.process_with_timestamp(content, sender_aci, sender_e164, None)
    }

    /// Files one decrypted [`Content`] into the encrypted DB inside a single atomic transaction,
    /// using `server_timestamp` for events (such as call offers) that carry no message timestamp.
    pub fn process_with_timestamp(
        &self,
        content: &Content,
        sender_aci: &str,
        sender_e164: Option<&str>,
        server_timestamp: Option<i64>,
    ) -> Result<Option<NewMessage>> {
        let now = now_millis();
        let mut read_elsewhere_threads = Vec::new();
        let mut group_call_updates: Vec<(i64, Option<String>)> = Vec::new();

        let created = self.store.transaction(|conn| {
            let dao = ChatDao::new(conn);
            let mut created = None;

            match content.content.as_ref() {
                Some(content::Content::DataMessage(dm)) if sender_aci != self.self_aci => {
                    created = self.incoming(
                        &dao,
                        dm,
                        sender_aci,
                        sender_e164,
                        now,
                        &mut group_call_updates,
                    )?;
                }
                Some(content::Content::EditMessage(em)) if sender_aci != self.self_aci => {
                    let rid = self.upsert_recipient(&dao, sender_aci, sender_e164)?;
                    if !dao.thread_by_recipient(rid)?.is_some_and(|t| t.blocked) {
                        self.apply_edit(&dao, em, Some(rid), now)?;
                    }
                }
                Some(content::Content::CallMessage(cm)) if sender_aci != self.self_aci => {
                    if let Some(offer) = cm.offer.as_ref() {
                        created = self.record_call_offer(
                            &dao,
                            offer,
                            sender_aci,
                            sender_e164,
                            server_timestamp,
                            now,
                        )?;
                    }
                }
                Some(content::Content::SyncMessage(sync)) => {
                    if let Some(sync_message::Content::Sent(sent)) = sync.content.as_ref() {
                        if let Some(tid) =
                            self.apply_sync_sent(&dao, sent, now, &mut group_call_updates)?
                        {
                            read_elsewhere_threads.push(tid);
                        }
                        if let Some(edit) = sent.edit_message.as_ref() {
                            self.apply_edit(&dao, edit, None, now)?;
                        }
                    } else if let Some(sync_message::Content::ViewOnceOpen(open)) =
                        sync.content.as_ref()
                    {
                        self.apply_view_once_open(&dao, open)?;
                    } else if let Some(sync_message::Content::MessageRequestResponse(answer)) =
                        sync.content.as_ref()
                    {
                        self.apply_request_answer(&dao, answer)?;
                    } else if let Some(sync_message::Content::CallLinkUpdate(clu)) =
                        sync.content.as_ref()
                        && let Some(root_key) = clu.root_key.as_deref()
                        && let Ok(room_id) = call_link_room_id_b64(root_key)
                    {
                        CallLinkDao::new(conn).upsert_from_sync(
                            &room_id,
                            root_key,
                            clu.admin_passkey.as_deref(),
                            false,
                            now,
                        )?;
                    }
                    for r in &sync.read {
                        if let Some(tid) = self.apply_read_elsewhere(&dao, r, now)? {
                            read_elsewhere_threads.push(tid);
                        }
                    }
                }
                Some(content::Content::ReceiptMessage(rm)) => {
                    let from = if sender_aci != self.self_aci {
                        Some(self.upsert_recipient(&dao, sender_aci, sender_e164)?)
                    } else {
                        None
                    };
                    self.apply_receipt(&dao, rm, from, server_timestamp.unwrap_or(now))?;
                }
                _ => {}
            }

            Ok(created)
        })?;

        for tid in read_elsewhere_threads {
            self.events.on_read_elsewhere(tid);
        }
        for (tid, era_id) in group_call_updates {
            self.events.on_group_call_update(tid, era_id);
        }
        Ok(created)
    }

    /// Files a message written on this device as `STATUS_SENDING` for the send queue.
    pub fn outgoing(
        &self,
        thread_id: i64,
        text: Option<&str>,
        reply_to: Option<i64>,
        file: Option<AttachmentRow>,
        poll: Option<PollRow>,
    ) -> Result<Option<i64>> {
        let now = now_millis();
        let labels = self.labels.get();
        let id = self.store.transaction(|conn| {
            let dao = ChatDao::new(conn);
            let Some(thread) = dao.thread(thread_id)? else {
                return Ok(None);
            };
            if let Some(rid) = thread.recipient_id {
                dao.accept_recipient(rid)?;
            } else {
                dao.drop_request(thread_id)?;
            }
            let quoted = match reply_to {
                Some(mid) => dao.message(mid)?,
                None => None,
            };
            let quote_author_id = match &quoted {
                Some(q) => match q.sender_id {
                    Some(sid) => Some(sid),
                    None => Some(self.upsert_recipient(&dao, &self.self_aci, None)?),
                },
                None => None,
            };
            let quote_text = match &quoted {
                Some(q) => {
                    if let Some(b) = q.body.as_deref().filter(|b| !b.trim().is_empty()) {
                        Some(b.to_string())
                    } else {
                        let first = dao.attachments_of(q.id)?.into_iter().next();
                        let label = match first {
                            Some(a) if a.voice_note => labels.voice_note.clone(),
                            Some(a) if a.content_type.starts_with("image/") => labels.photo.clone(),
                            Some(a) => a
                                .file_name
                                .filter(|n| !n.trim().is_empty())
                                .unwrap_or_else(|| labels.file.clone()),
                            None => labels.attachment.clone(),
                        };
                        Some(label)
                    }
                }
                None => None,
            };

            let has_file = file.is_some();
            let id = dao.insert_message(&MessageRow {
                id: 0,
                thread_id,
                sender_id: None,
                sent_at: now,
                received_at: now,
                body: text.map(ToOwned::to_owned),
                attachment_count: i32::from(has_file),
                status: MESSAGE_STATUS_SENDING,
                expires_in: thread.expire_timer,
                expire_started_at: (thread.expire_timer > 0).then_some(now),
                unread: false,
                quote_text,
                quote_author_id,
                edited: false,
                quote_sent_at: quoted.as_ref().map(|q| q.sent_at),
                kind: MESSAGE_KIND_NORMAL,
                revision_at: None,
            })?;

            let fallback_kind = file.as_ref().map(|f| {
                if f.voice_note {
                    labels.voice_note.as_str()
                } else if f.content_type.starts_with("image/") {
                    labels.photo.as_str()
                } else {
                    labels.file.as_str()
                }
            });
            if let Some(mut f) = file {
                f.message_id = id;
                dao.insert_attachment(&f)?;
            }
            let snip = match poll {
                Some(mut p) => {
                    p.message_id = id;
                    dao.insert_poll(&p)?;
                    poll_snippet(&labels, &p.question)
                }
                None => make_snippet(text, fallback_kind),
            };
            dao.touch_thread(thread_id, now, Some(&snip), 0)?;
            Ok(Some(id))
        })?;
        Ok(id)
    }

    pub fn edit_locally(&self, message_id: i64, text: &str, at: i64) -> Result<()> {
        self.store.transaction(|conn| {
            let dao = ChatDao::new(conn);
            let Some(target) = dao.message(message_id)? else {
                return Ok(());
            };
            dao.edit_message(message_id, Some(text), at)?;
            if dao.last_message(target.thread_id)?.map(|m| m.id) == Some(message_id) {
                let snip = make_snippet_count(&self.labels.get(), Some(text), 0);
                dao.set_snippet(target.thread_id, Some(&snip))?;
            }
            Ok(())
        })?;
        Ok(())
    }

    pub fn delete_locally(&self, message_id: i64) -> Result<()> {
        self.store.transaction(|conn| {
            let dao = ChatDao::new(conn);
            let Some(target) = dao.message(message_id)? else {
                return Ok(());
            };
            dao.delete_message(message_id)?;
            clean_up_orphans(&dao)?;
            let snip = match dao.last_message(target.thread_id)? {
                Some(last) => stored_snippet(&dao, &self.labels.get(), &last)?,
                None => String::new(),
            };
            dao.set_snippet(target.thread_id, Some(&snip))?;
            Ok(())
        })?;
        Ok(())
    }

    /// Closes our own poll once its end, sent `at`, has gone out.
    pub fn end_poll_locally(&self, message_id: i64, at: i64) -> Result<()> {
        self.store.transaction(|conn| {
            let dao = ChatDao::new(conn);
            let Some(target) = dao.message(message_id)? else {
                return Ok(());
            };
            file_poll_end(&dao, &self.labels.get(), &target, at, now_millis())
        })?;
        Ok(())
    }

    pub fn clear_conversation(&self, thread_id: i64) -> Result<()> {
        self.store.transaction(|conn| {
            let dao = ChatDao::new(conn);
            dao.delete_messages(thread_id)?;
            clean_up_orphans(&dao)?;
            dao.clear_thread(thread_id)?;
            Ok(())
        })?;
        Ok(())
    }

    pub fn clean_up(&self) -> Result<()> {
        self.store
            .transaction(|conn| clean_up_orphans(&ChatDao::new(conn)))?;
        Ok(())
    }

    pub fn note(&self, thread_id: i64, text: &str) -> Result<()> {
        let now = now_millis();
        self.store.transaction(|conn| {
            let dao = ChatDao::new(conn);
            insert_event(&dao, thread_id, None, now, now, text, false)?;
            Ok(())
        })?;
        Ok(())
    }

    pub fn thread_with(&self, recipient_id: i64) -> Result<i64> {
        Ok(self
            .store
            .transaction(|conn| direct_thread(&ChatDao::new(conn), recipient_id))?)
    }

    // --- Internal filing logic ---

    fn incoming(
        &self,
        dao: &ChatDao<'_>,
        message: &DataMessage,
        sender_aci: &str,
        sender_e164: Option<&str>,
        now: i64,
        group_call_updates: &mut Vec<(i64, Option<String>)>,
    ) -> still_store::Result<Option<NewMessage>> {
        let sender = self.upsert_recipient(dao, sender_aci, sender_e164)?;
        if let Some(pk) = message.profile_key.as_deref() {
            dao.set_recipient_profile_key(sender, pk)?;
        }
        let thread = match message.group_v2.as_ref() {
            Some(gv2) => group_thread(dao, gv2)?,
            None => conversation_with(dao, sender)?,
        };
        let Some(thread) = thread else {
            return Ok(None);
        };
        if dao.thread(thread)?.is_some_and(|t| t.blocked) {
            return Ok(None);
        }
        if let Some(gcu) = message.group_call_update.as_ref() {
            group_call_updates.push((thread, gcu.era_id.clone().filter(|e| !e.is_empty())));
        }
        let (body, styles) = self.render_styled(dao, message)?;
        let displayable = is_displayable(message, body.as_deref());
        apply_timer(dao, thread, message, displayable)?;
        let Some(sent_at) = message.timestamp.map(|t| t as i64) else {
            return Ok(None);
        };
        self.apply_changes(dao, message, thread, Some(sender), sent_at, now)?;
        if let Some(ev) = event_text(&self.labels.get(), message) {
            insert_event(dao, thread, Some(sender), sent_at, now, &ev, false)?;
        }
        if !displayable {
            return Ok(None);
        }
        let Some(id) = self.insert_data_message(
            dao,
            thread,
            Some(sender),
            sent_at,
            now,
            message,
            body.as_deref(),
            &styles,
            1,
            None,
        )?
        else {
            return Ok(None);
        };
        Ok(Some(NewMessage {
            thread_id: thread,
            body: message_snippet(&self.labels.get(), message, body.as_deref()),
            message_id: id,
        }))
    }

    fn apply_sync_sent(
        &self,
        dao: &ChatDao<'_>,
        sent: &sync_message::Sent,
        now: i64,
        group_call_updates: &mut Vec<(i64, Option<String>)>,
    ) -> still_store::Result<Option<i64>> {
        let Some(message) = sent.message.as_ref() else {
            return Ok(None);
        };
        let thread = if let Some(gv2) = message.group_v2.as_ref() {
            match group_thread(dao, gv2)? {
                Some(tid) => tid,
                None => return Ok(None),
            }
        } else if let Some(dest) = parse_service_id(
            sent.destination_service_id.as_deref(),
            sent.destination_service_id_binary.as_deref(),
        ) {
            let rid = self.upsert_recipient(
                dao,
                &dest.service_id_string(),
                sent.destination_e164.as_deref(),
            )?;
            // Writing to someone, on any device, accepts them, as in Signal.
            if is_displayable(message, message.body.as_deref()) {
                dao.accept_recipient(rid)?;
            }
            direct_thread(dao, rid)?
        } else {
            return Ok(None);
        };

        if let Some(gcu) = message.group_call_update.as_ref() {
            group_call_updates.push((thread, gcu.era_id.clone().filter(|e| !e.is_empty())));
        }

        let (body, styles) = self.render_styled(dao, message)?;
        let displayable = is_displayable(message, body.as_deref());
        apply_timer(dao, thread, message, displayable)?;
        let Some(sent_at) = sent.timestamp.or(message.timestamp).map(|t| t as i64) else {
            return Ok(None);
        };
        self.apply_changes(dao, message, thread, None, sent_at, now)?;
        if let Some(ev) = event_text(&self.labels.get(), message) {
            insert_event(dao, thread, None, sent_at, now, &ev, false)?;
        }
        if displayable {
            let _ = self.insert_data_message(
                dao,
                thread,
                None,
                sent_at,
                now,
                message,
                body.as_deref(),
                &styles,
                0,
                sent.expiration_start_timestamp.map(|t| t as i64),
            )?;
            if let Some(stored) = dao.message_by(sent_at, None)? {
                for status in &sent.unidentified_status {
                    if let Some(dest) = parse_service_id(
                        status.destination_service_id.as_deref(),
                        status.destination_service_id_binary.as_deref(),
                    ) {
                        let rid = self.upsert_recipient(dao, &dest.service_id_string(), None)?;
                        dao.note_sent_to(stored.id, rid)?;
                    }
                }
            }
        }
        let _ = dao.mark_thread_read(thread, now)?;
        Ok(Some(thread))
    }

    fn apply_changes(
        &self,
        dao: &ChatDao<'_>,
        message: &DataMessage,
        thread: i64,
        sender_id: Option<i64>,
        sent_at: i64,
        now: i64,
    ) -> still_store::Result<()> {
        if let Some(vote) = message.poll_vote.as_ref()
            && let Some(author) = parse_service_id(None, vote.target_author_aci_binary.as_deref())
            && let Some(author_id) = self.message_author(dao, &author.service_id_string())?
            && let Some(ts) = vote.target_sent_timestamp
            && let Some(target) = dao.message_by(ts as i64, author_id)?
            && target.thread_id == thread
            && let Some(poll) = dao.poll(target.id)?
        {
            let mut positions = vote.option_indexes.clone();
            positions.sort_unstable();
            positions.dedup();
            if poll.accepts(&positions) {
                dao.put_poll_vote(
                    target.id,
                    &PollVoteRow {
                        voter_id: sender_id.unwrap_or(0),
                        vote_count: vote.vote_count.unwrap_or(0),
                        positions,
                    },
                )?;
            }
        }
        // Looking the poll up by its sender is what keeps anyone else from ending it.
        if let Some(ts) = message
            .poll_terminate
            .as_ref()
            .and_then(|t| t.target_sent_timestamp)
            && let Some(target) = dao.message_by(ts as i64, sender_id)?
            && target.thread_id == thread
        {
            file_poll_end(dao, &self.labels.get(), &target, sent_at, now)?;
        }
        if let Some(reaction) = message.reaction.as_ref()
            && let Some(author) = parse_service_id(
                reaction.target_author_aci.as_deref(),
                reaction.target_author_aci_binary.as_deref(),
            )
        {
            let author_id = self.message_author(dao, &author.service_id_string())?;
            if let (Some(author_id), Some(ts)) = (author_id, reaction.target_sent_timestamp)
                && let Some(target) = dao.message_by(ts as i64, author_id)?
            {
                let reactor_id = sender_id.unwrap_or(0);
                let emoji = reaction.emoji.as_deref().unwrap_or("");
                if reaction.remove == Some(true) || emoji.is_empty() {
                    dao.remove_reaction(target.id, reactor_id)?;
                } else {
                    dao.put_reaction(target.id, reactor_id, emoji)?;
                }
            }
        }
        if let Some(del_ts) = message
            .delete
            .as_ref()
            .and_then(|d| d.target_sent_timestamp)
            && let Some(target) = dao.message_by(del_ts as i64, sender_id)?
        {
            dao.delete_message(target.id)?;
            clean_up_orphans(dao)?;
            let snip = match dao.last_message(target.thread_id)? {
                Some(last) => stored_snippet(dao, &self.labels.get(), &last)?,
                None => String::new(),
            };
            dao.set_snippet(target.thread_id, Some(&snip))?;
            let unread = dao.count_unread(target.thread_id)?;
            dao.set_thread_unread(target.thread_id, unread)?;
        }
        Ok(())
    }

    /// The `senderId` of messages written by `aci`: inner `None` for our own, outer `None` for
    /// someone we have never seen.
    fn message_author(
        &self,
        dao: &ChatDao<'_>,
        aci: &str,
    ) -> still_store::Result<Option<Option<i64>>> {
        if aci == self.self_aci {
            return Ok(Some(None));
        }
        Ok(dao.recipient_by_aci(aci)?.map(|r| Some(r.id)))
    }

    fn apply_edit(
        &self,
        dao: &ChatDao<'_>,
        edit: &EditMessage,
        sender_id: Option<i64>,
        now: i64,
    ) -> still_store::Result<()> {
        let Some(target_ts) = edit.target_sent_timestamp else {
            return Ok(());
        };
        let Some(target) = dao.message_by(target_ts as i64, sender_id)? else {
            return Ok(());
        };
        let Some(dm) = edit.data_message.as_ref() else {
            return Ok(());
        };
        let (Some(body), styles) = self.render_styled(dao, dm)? else {
            return Ok(());
        };
        let rev_at = dm.timestamp.map(|t| t as i64).unwrap_or(now);
        dao.edit_message(target.id, Some(&body), rev_at)?;
        dao.set_body_styles(target.id, &style_rows(&styles))?;
        dao.set_link_preview(target.id, link_preview_of(dm, target.id).as_ref())?;
        if dao.last_message(target.thread_id)?.map(|m| m.id) == Some(target.id) {
            let snip = make_snippet_count(&self.labels.get(), Some(&body), target.attachment_count);
            dao.set_snippet(target.thread_id, Some(&snip))?;
        }
        Ok(())
    }

    fn apply_read_elsewhere(
        &self,
        dao: &ChatDao<'_>,
        read: &sync_message::Read,
        now: i64,
    ) -> still_store::Result<Option<i64>> {
        let Some(aci) = parse_service_id(
            read.sender_aci.as_deref(),
            read.sender_aci_binary.as_deref(),
        ) else {
            return Ok(None);
        };
        let Some(sender) = dao.recipient_by_aci(&aci.service_id_string())? else {
            return Ok(None);
        };
        let Some(sent_at) = read.timestamp.map(|t| t as i64) else {
            return Ok(None);
        };
        let Some(thread) = dao.thread_of_message(sent_at, Some(sender.id))? else {
            return Ok(None);
        };
        dao.mark_messages_read_up_to(thread, sent_at, now)?;
        let left = dao.count_unread(thread)?;
        dao.set_thread_unread(thread, left)?;
        Ok((left == 0).then_some(thread))
    }

    /// Raises the ticks of our messages, and notes who the receipt came from and when.
    fn apply_receipt(
        &self,
        dao: &ChatDao<'_>,
        receipt: &ReceiptMessage,
        from: Option<i64>,
        at: i64,
    ) -> still_store::Result<()> {
        let status = match receipt.r#type() {
            receipt_message::Type::Delivery => MESSAGE_STATUS_DELIVERED,
            receipt_message::Type::Read => MESSAGE_STATUS_READ,
            _ => return Ok(()),
        };
        let timestamps: Vec<i64> = receipt.timestamp.iter().map(|&t| t as i64).collect();
        dao.raise_status(&timestamps, status)?;
        if let Some(from) = from {
            dao.note_receipt(&timestamps, from, status == MESSAGE_STATUS_READ, at)?;
        }
        Ok(())
    }

    /// Another of our devices opened a view-once message: it cannot be opened here any more.
    fn apply_view_once_open(
        &self,
        dao: &ChatDao<'_>,
        open: &sync_message::ViewOnceOpen,
    ) -> still_store::Result<()> {
        let Some(aci) = parse_service_id(
            open.sender_aci.as_deref(),
            open.sender_aci_binary.as_deref(),
        ) else {
            return Ok(());
        };
        let Some(sender) = dao.recipient_by_aci(&aci.service_id_string())? else {
            return Ok(());
        };
        let Some(sent_at) = open.timestamp.map(|t| t as i64) else {
            return Ok(());
        };
        if let Some(message) = dao.message_by(sent_at, Some(sender.id))? {
            forget_view_once(dao, message.id)?;
        }
        Ok(())
    }

    /// Applies the answer to a message request given on another of the account's devices.
    fn apply_request_answer(
        &self,
        dao: &ChatDao<'_>,
        answer: &sync_message::MessageRequestResponse,
    ) -> still_store::Result<()> {
        use sync_message::message_request_response::Type;
        let (thread, recipient) =
            if let Some(gid) = answer.group_id.as_deref().filter(|g| !g.is_empty()) {
                (
                    dao.thread_by_group(&BASE64.encode(gid))?.map(|t| t.id),
                    None,
                )
            } else if let Some(who) = parse_service_id(
                answer.thread_aci.as_deref(),
                answer.thread_aci_binary.as_deref(),
            ) {
                let rid = self.upsert_recipient(dao, &who.service_id_string(), None)?;
                (dao.thread_by_recipient(rid)?.map(|t| t.id), Some(rid))
            } else {
                return Ok(());
            };
        let accept = matches!(answer.r#type(), Type::Accept);
        let block = matches!(
            answer.r#type(),
            Type::Block | Type::BlockAndDelete | Type::BlockAndSpam
        );
        let delete = matches!(answer.r#type(), Type::Delete | Type::BlockAndDelete);
        if accept && let Some(rid) = recipient {
            dao.accept_recipient(rid)?;
        }
        let Some(thread) = thread else {
            return Ok(());
        };
        if accept {
            dao.drop_request(thread)?;
            dao.set_blocked(thread, false)?;
        }
        if block {
            dao.drop_request(thread)?;
            dao.set_blocked(thread, true)?;
        }
        if delete {
            dao.delete_messages(thread)?;
            clean_up_orphans(dao)?;
            dao.clear_thread(thread)?;
        }
        Ok(())
    }

    fn record_call_offer(
        &self,
        dao: &ChatDao<'_>,
        offer: &call_message::Offer,
        sender_aci: &str,
        sender_e164: Option<&str>,
        server_timestamp: Option<i64>,
        now: i64,
    ) -> still_store::Result<Option<NewMessage>> {
        let rid = self.upsert_recipient(dao, sender_aci, sender_e164)?;
        let Some(thread) = conversation_with(dao, rid)? else {
            return Ok(None);
        };
        if dao.thread(thread)?.is_some_and(|t| t.blocked) {
            return Ok(None);
        }
        let labels = self.labels.get();
        let text = if offer.r#type() == call_message::offer::Type::OfferVideoCall {
            &labels.video_call
        } else {
            &labels.voice_call
        };
        // CallMessage.Offer.id is a random 64-bit call identifier, NEVER a timestamp.
        let sent_at = server_timestamp.filter(|&ts| ts > 0).unwrap_or(now);
        let Some(id) = insert_event(dao, thread, Some(rid), sent_at, now, text, true)? else {
            return Ok(None);
        };
        Ok(Some(NewMessage {
            thread_id: thread,
            body: text.to_string(),
            message_id: id,
        }))
    }

    /// The text to store for a message, with the names of mentioned people written in, and the
    /// styles over that text. A message without text gets a placeholder and no styles.
    fn render_styled(
        &self,
        dao: &ChatDao<'_>,
        message: &DataMessage,
    ) -> still_store::Result<(Option<String>, Vec<StyleSpan>)> {
        use still_signal::proto::signalservice::body_range::AssociatedValue;

        if let Some(poll) = poll_of(message) {
            return Ok((Some(poll.question), Vec::new()));
        }
        let labels = self.labels.get();
        if let Some(text) = message.body.as_deref().filter(|b| !b.trim().is_empty()) {
            let mut mentions = Vec::new();
            let mut styles = Vec::new();
            for r in &message.body_ranges {
                let start = r.start.unwrap_or(0) as usize;
                let length = r.length.unwrap_or(1) as usize;
                let aci = match r.associated_value.as_ref() {
                    Some(AssociatedValue::MentionAci(s)) => {
                        parse_service_id(Some(s.as_str()), None)
                    }
                    Some(AssociatedValue::MentionAciBinary(b)) => {
                        parse_service_id(None, Some(b.as_slice()))
                    }
                    Some(AssociatedValue::Style(style)) => {
                        if let Some(style) = TextStyle::from_proto(*style) {
                            styles.push(StyleAt {
                                start,
                                length,
                                style,
                            });
                        }
                        None
                    }
                    None => None,
                };
                if let Some(aci) = aci {
                    let aci_str = aci.service_id_string();
                    let name = if aci_str == self.self_aci {
                        labels.mention_you.clone()
                    } else {
                        dao.name_of(&aci_str)?
                            .unwrap_or_else(|| labels.mention_someone.clone())
                    };
                    mentions.push(MentionAt {
                        start,
                        length,
                        name,
                    });
                }
            }
            let (body, spans) = formatting::render(text, &mentions, &styles);
            return Ok((Some(body), spans));
        }
        let placeholder = if message.is_view_once == Some(true) {
            Some(&labels.view_once)
        } else if let Some(sticker) = message.sticker.as_ref() {
            if sticker.data.is_some() {
                None
            } else {
                Some(&labels.sticker)
            }
        } else if !message.contact.is_empty() {
            Some(&labels.contact)
        } else if message.poll_create.is_some() {
            Some(&labels.poll_unsupported)
        } else if message.payment.is_some() {
            Some(&labels.payment)
        } else if message.gift_badge.is_some() {
            Some(&labels.badge)
        } else {
            None
        };
        Ok((placeholder.map(ToOwned::to_owned), Vec::new()))
    }

    #[allow(clippy::too_many_arguments)]
    fn insert_data_message(
        &self,
        dao: &ChatDao<'_>,
        thread: i64,
        sender_id: Option<i64>,
        sent_at: i64,
        now: i64,
        message: &DataMessage,
        body: Option<&str>,
        styles: &[StyleSpan],
        unread_delta: i32,
        expire_started_at: Option<i64>,
    ) -> still_store::Result<Option<i64>> {
        if dao.count_message(thread, sent_at, sender_id)? > 0 {
            return Ok(None);
        }
        let labels = self.labels.get();
        let expires_in = message.expire_timer.unwrap_or(0) as i32;
        let expire_started =
            expire_started_at.or_else(|| (sender_id.is_none() && expires_in > 0).then_some(now));
        let (quote_text, quote_author_id, quote_sent_at) = match message.quote.as_ref() {
            Some(q) => {
                let qt = q
                    .text
                    .as_deref()
                    .filter(|s| !s.trim().is_empty())
                    .unwrap_or(&labels.attachment)
                    .to_string();
                let qa =
                    match parse_service_id(q.author_aci.as_deref(), q.author_aci_binary.as_deref())
                    {
                        Some(sid) => {
                            Some(self.upsert_recipient(dao, &sid.service_id_string(), None)?)
                        }
                        None => None,
                    };
                (Some(qt), qa, q.id.map(|id| id as i64))
            }
            None => (None, None, None),
        };

        let view_once = message.is_view_once == Some(true);
        let mut pointers = message.attachments.clone();
        if !view_once && let Some(st) = message.sticker.as_ref().and_then(|s| s.data.clone()) {
            pointers.push(st);
        }
        // One we sent can never be viewed here: its photo is not even fetched.
        if view_once && sender_id.is_none() {
            pointers.clear();
        }

        let id = dao.insert_message(&MessageRow {
            id: 0,
            thread_id: thread,
            sender_id,
            sent_at,
            received_at: now,
            body: body.map(ToOwned::to_owned),
            attachment_count: pointers.len() as i32,
            status: MESSAGE_STATUS_SENT,
            expires_in,
            expire_started_at: expire_started,
            unread: unread_delta > 0,
            quote_text,
            quote_author_id,
            edited: false,
            quote_sent_at,
            kind: MESSAGE_KIND_NORMAL,
            revision_at: None,
        })?;

        for ptr in pointers {
            let voice_note = (ptr.flags.unwrap_or(0) & VOICE_FLAG) != 0;
            dao.insert_attachment(&AttachmentRow {
                id: 0,
                message_id: id,
                pointer: Some(ptr.encode_to_vec()),
                content_type: ptr
                    .content_type
                    .unwrap_or_else(|| "application/octet-stream".into()),
                file_name: ptr.file_name,
                size: i64::from(ptr.size.unwrap_or(0)),
                voice_note,
                local_path: None,
            })?;
        }

        if let Some(mut poll) = poll_of(message) {
            poll.message_id = id;
            dao.insert_poll(&poll)?;
        }
        if !styles.is_empty() {
            dao.set_body_styles(id, &style_rows(styles))?;
        }
        if let Some(preview) = link_preview_of(message, id) {
            dao.set_link_preview(id, Some(&preview))?;
        }
        let contacts = shared_contacts_of(message, id);
        if !contacts.is_empty() {
            dao.insert_shared_contacts(id, &contacts)?;
        }
        if view_once {
            // A view-once message sent from another of our devices cannot be viewed here.
            dao.set_view_once(id, sender_id.is_none())?;
        }

        let snip = message_snippet(&labels, message, body);
        dao.touch_thread(thread, sent_at, Some(&snip), unread_delta)?;
        Ok(Some(id))
    }

    fn upsert_recipient(
        &self,
        dao: &ChatDao<'_>,
        service_id: &str,
        e164: Option<&str>,
    ) -> still_store::Result<i64> {
        // Never store a PNI ("PNI:...") into `recipient.aci`.
        if service_id.starts_with("PNI:") {
            if let Some(existing) = dao.recipient_by_pni(service_id)? {
                return Ok(existing.id);
            }
            return dao.insert_recipient(&RecipientRow {
                id: 0,
                aci: None,
                pni: Some(service_id.to_string()),
                e164: e164.map(ToOwned::to_owned),
                name: None,
                profile_key: None,
                profile_name: None,
                profile_fetched_at: 0,
                expire_timer_version: 1,
            });
        }
        if let Some(existing) = dao.recipient_by_aci(service_id)? {
            if let Some(num) = e164
                && existing.e164.as_deref() != Some(num)
            {
                dao.set_recipient_number(existing.id, num)?;
            }
            return Ok(existing.id);
        }
        dao.insert_recipient(&RecipientRow {
            id: 0,
            aci: Some(service_id.to_string()),
            pni: None,
            e164: e164.map(ToOwned::to_owned),
            name: None,
            profile_key: None,
            profile_name: None,
            profile_fetched_at: 0,
            expire_timer_version: 1,
        })
    }
}

/// The conversation a message or call from `sender` goes into, made if needed. Someone neither
/// among the contacts nor accepted starts a message request. With "block unknown" on, nothing from
/// such a person is kept, nor more from someone whose request is still open: None.
fn conversation_with(dao: &ChatDao<'_>, sender: i64) -> still_store::Result<Option<i64>> {
    let existing = dao.thread_by_recipient(sender)?;
    let request = match &existing {
        Some(t) => dao.is_request(t.id)?,
        None => !dao.is_accepted(sender)?,
    };
    if request && dao.blocks_unknown()? {
        return Ok(None);
    }
    if let Some(t) = existing {
        return Ok(Some(t.id));
    }
    let id = direct_thread(dao, sender)?;
    if request {
        dao.mark_request(id)?;
    }
    Ok(Some(id))
}

fn direct_thread(dao: &ChatDao<'_>, recipient_id: i64) -> still_store::Result<i64> {
    if let Some(existing) = dao.thread_by_recipient(recipient_id)? {
        return Ok(existing.id);
    }
    dao.insert_thread(&ThreadRow {
        id: 0,
        recipient_id: Some(recipient_id),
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
    })
}

fn group_thread(dao: &ChatDao<'_>, group: &GroupContextV2) -> still_store::Result<Option<i64>> {
    let Some(raw) = group.master_key.as_deref() else {
        return Ok(None);
    };
    let Ok(master_key) = <[u8; 32]>::try_from(raw) else {
        return Ok(None);
    };
    let group_id = group_id_b64_from_master_key(master_key);
    if let Some(existing) = dao.thread_by_group(&group_id)? {
        if let Some(rev) = group.revision {
            dao.mark_group_stale(existing.id, rev as i32)?;
        }
        return Ok(Some(existing.id));
    }
    let id = dao.insert_thread(&ThreadRow {
        id: 0,
        recipient_id: None,
        group_id: Some(group_id),
        group_master_key: Some(master_key.to_vec()),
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
    Ok(Some(id))
}

fn apply_timer(
    dao: &ChatDao<'_>,
    thread: i64,
    message: &DataMessage,
    displayable: bool,
) -> still_store::Result<()> {
    if message.group_v2.is_some() || message.reaction.is_some() || message.delete.is_some() {
        return Ok(());
    }
    let is_timer_update = (message.flags.unwrap_or(0) & FLAG_TIMER_UPDATE) != 0;
    if !is_timer_update && !displayable {
        return Ok(());
    }
    if let Some(t) = dao.thread(thread)? {
        if let Some(rid) = t.recipient_id
            && let Some(recipient) = dao.recipient(rid)?
        {
            if let Some(ver) = message.expire_timer_version {
                let ver_i32 = ver as i32;
                if ver_i32 < recipient.expire_timer_version {
                    return Ok(());
                }
                dao.raise_timer_version(rid, ver_i32)?;
            } else if !is_timer_update && message.expire_timer.is_none() {
                return Ok(());
            }
        }
        let seconds = message.expire_timer.unwrap_or(0) as i32;
        if t.expire_timer != seconds {
            dao.set_expire_timer(thread, seconds)?;
        }
    }
    Ok(())
}

fn style_rows(spans: &[StyleSpan]) -> Vec<(u32, u32, i32)> {
    spans
        .iter()
        .map(|s| (s.start, s.length, s.style as i32))
        .collect()
}

/// The preview of the first link in a message, if it has one with a title or description.
fn link_preview_of(message: &DataMessage, message_id: i64) -> Option<LinkPreviewRow> {
    let p = message.preview.first()?;
    let url = p.url.as_deref().filter(|u| !u.trim().is_empty())?;
    let clean = |t: Option<&str>| {
        t.map(str::trim)
            .filter(|t| !t.is_empty())
            .map(ToOwned::to_owned)
    };
    let title = clean(p.title.as_deref());
    let description = clean(p.description.as_deref());
    (title.is_some() || description.is_some()).then(|| LinkPreviewRow {
        message_id,
        url: url.to_owned(),
        title,
        description,
    })
}

/// The contact cards in a message: a name for each, and its phone numbers.
fn shared_contacts_of(message: &DataMessage, message_id: i64) -> Vec<SharedContactRow> {
    message
        .contact
        .iter()
        .filter_map(|c| {
            let numbers: Vec<String> = c
                .number
                .iter()
                .filter_map(|n| n.value.as_deref().map(str::trim))
                .filter(|n| !n.is_empty())
                .map(ToOwned::to_owned)
                .collect();
            let name = c
                .name
                .as_ref()
                .and_then(|n| {
                    let parts: Vec<&str> = [
                        n.prefix.as_deref(),
                        n.given_name.as_deref(),
                        n.middle_name.as_deref(),
                        n.family_name.as_deref(),
                        n.suffix.as_deref(),
                    ]
                    .into_iter()
                    .flatten()
                    .map(str::trim)
                    .filter(|p| !p.is_empty())
                    .collect();
                    (!parts.is_empty())
                        .then(|| parts.join(" "))
                        .or_else(|| n.nickname.clone().filter(|s| !s.trim().is_empty()))
                })
                .or_else(|| c.organization.clone().filter(|s| !s.trim().is_empty()))
                .or_else(|| numbers.first().cloned())?;
            Some(SharedContactRow {
                message_id,
                name,
                numbers,
            })
        })
        .collect()
}

/// Deletes what a view-once message showed, and marks it as opened.
pub(crate) fn forget_view_once(dao: &ChatDao<'_>, message_id: i64) -> still_store::Result<()> {
    for file in dao.attachments_of(message_id)? {
        if let Some(path) = file.local_path.as_deref() {
            let _ = std::fs::remove_file(path);
        }
        dao.delete_attachment(file.id)?;
    }
    dao.set_attachment_count(message_id, 0)?;
    dao.set_view_once(message_id, true)
}

fn clean_up_orphans(dao: &ChatDao<'_>) -> still_store::Result<()> {
    dao.delete_orphan_reactions()?;
    dao.delete_orphan_polls()?;
    dao.delete_orphan_extras()?;
    for path in dao.orphan_attachment_paths()? {
        let _ = std::fs::remove_file(path);
    }
    dao.delete_orphan_attachments()?;
    Ok(())
}

fn insert_event(
    dao: &ChatDao<'_>,
    thread: i64,
    sender_id: Option<i64>,
    sent_at: i64,
    now: i64,
    text: &str,
    unread: bool,
) -> still_store::Result<Option<i64>> {
    if dao.count_message(thread, sent_at, sender_id)? > 0 {
        return Ok(None);
    }
    let id = dao.insert_message(&MessageRow {
        id: 0,
        thread_id: thread,
        sender_id,
        sent_at,
        received_at: now,
        body: Some(text.to_string()),
        attachment_count: 0,
        status: MESSAGE_STATUS_SENT,
        expires_in: 0,
        expire_started_at: None,
        unread,
        quote_text: None,
        quote_author_id: None,
        edited: false,
        quote_sent_at: None,
        kind: MESSAGE_KIND_EVENT,
        revision_at: None,
    })?;
    dao.touch_thread(thread, sent_at, Some(text), i32::from(unread))?;
    Ok(Some(id))
}

fn is_displayable(message: &DataMessage, body: Option<&str>) -> bool {
    message.reaction.is_none()
        && message.delete.is_none()
        && message.poll_vote.is_none()
        && message.poll_terminate.is_none()
        && (body.is_some_and(|b| !b.trim().is_empty())
            || !message.attachments.is_empty()
            || message.sticker.as_ref().is_some_and(|s| s.data.is_some()))
}

fn event_text(labels: &Labels, message: &DataMessage) -> Option<String> {
    if (message.flags.unwrap_or(0) & FLAG_TIMER_UPDATE) != 0 {
        let secs = message.expire_timer.unwrap_or(0);
        return Some(if secs == 0 {
            labels.timer_off.clone()
        } else {
            fill(&labels.timer_set, labels.duration(secs))
        });
    }
    if message
        .group_v2
        .as_ref()
        .is_some_and(|g| g.group_change.is_some())
        && message.body.is_none()
        && message.attachments.is_empty()
        && message.reaction.is_none()
        && message.delete.is_none()
    {
        return Some(labels.group_updated.clone());
    }
    if message
        .group_call_update
        .as_ref()
        .and_then(|g| g.era_id.as_deref())
        .is_some_and(|e| !e.is_empty())
    {
        return Some(labels.group_call_started.clone());
    }
    None
}

fn message_kind_label<'a>(labels: &'a Labels, message: &DataMessage) -> Option<&'a str> {
    if message.sticker.is_some() {
        return Some(&labels.sticker);
    }
    let first = message.attachments.first()?;
    if (first.flags.unwrap_or(0) & VOICE_FLAG) != 0 {
        Some(&labels.voice_note)
    } else if first
        .content_type
        .as_deref()
        .is_some_and(|ct| ct.starts_with("image/"))
    {
        Some(&labels.photo)
    } else {
        Some(&labels.file)
    }
}

/// The poll a message carries; `None` for one without a question or options.
fn poll_of(message: &DataMessage) -> Option<PollRow> {
    let create = message.poll_create.as_ref()?;
    let question = create
        .question
        .as_deref()
        .filter(|q| !q.trim().is_empty())?;
    if create.options.is_empty() {
        return None;
    }
    Some(PollRow {
        message_id: 0,
        question: question.to_owned(),
        allow_multiple: create.allow_multiple == Some(true),
        ended: false,
        options: create.options.clone(),
        votes: Vec::new(),
    })
}

/// Marks a poll as ended and says so in the conversation, once.
fn file_poll_end(
    dao: &ChatDao<'_>,
    labels: &Labels,
    target: &MessageRow,
    sent_at: i64,
    now: i64,
) -> still_store::Result<()> {
    let Some(poll) = dao.poll(target.id)?.filter(|p| !p.ended) else {
        return Ok(());
    };
    dao.end_poll(target.id)?;
    let text = fill(&labels.poll_ended, &poll.question);
    insert_event(
        dao,
        target.thread_id,
        target.sender_id,
        sent_at,
        now,
        &text,
        false,
    )?;
    Ok(())
}

pub(crate) fn poll_snippet(labels: &Labels, question: &str) -> String {
    make_snippet(Some(&fill(&labels.poll_question, question)), None)
}

fn message_snippet(labels: &Labels, message: &DataMessage, body: Option<&str>) -> String {
    match poll_of(message) {
        Some(poll) => poll_snippet(labels, &poll.question),
        None => make_snippet(body, message_kind_label(labels, message)),
    }
}

/// The preview line for a message that is already stored.
pub(crate) fn stored_snippet(
    dao: &ChatDao<'_>,
    labels: &Labels,
    message: &MessageRow,
) -> still_store::Result<String> {
    Ok(match dao.poll(message.id)? {
        Some(poll) => poll_snippet(labels, &poll.question),
        None => make_snippet_count(labels, message.body.as_deref(), message.attachment_count),
    })
}

fn make_snippet(body: Option<&str>, kind: Option<&str>) -> String {
    if let Some(b) = body.filter(|s| !s.trim().is_empty()) {
        b.chars().take(120).collect()
    } else {
        kind.unwrap_or("").to_string()
    }
}

fn make_snippet_count(labels: &Labels, body: Option<&str>, attachments: i32) -> String {
    make_snippet(
        body,
        (attachments > 0).then_some(labels.attachment.as_str()),
    )
}

#[cfg(test)]
mod tests {
    use super::*;
    use rand::RngCore;
    use still_signal::proto::signalservice::{
        AttachmentPointer, BodyRange, Preview, SyncMessage, body_range, data_message,
    };
    use still_store::DB_KEY_LEN;

    struct TestSink;
    impl EventSink for TestSink {}

    fn temp_store(label: &str) -> (StillStore, std::path::PathBuf) {
        let mut suffix = [0u8; 8];
        rand::rng().fill_bytes(&mut suffix);
        let hex: String = suffix.iter().map(|b| format!("{b:02x}")).collect();
        let path = std::env::temp_dir().join(format!("still_proc_{label}_{hex}.db"));
        let mut key = [0u8; DB_KEY_LEN];
        rand::rng().fill_bytes(&mut key);
        (StillStore::open(&path, &key).unwrap(), path)
    }

    fn cleanup(path: &std::path::Path) {
        for ext in ["", "-wal", "-shm", "-journal"] {
            let mut s = path.as_os_str().to_os_string();
            s.push(ext);
            let _ = std::fs::remove_file(s);
        }
    }

    #[test]
    fn record_call_offer_uses_server_timestamp_not_random_call_id() {
        let (store, path) = temp_store("call_ts");
        let proc = EnvelopeProcessor::new(
            store.clone(),
            "11111111-1111-1111-1111-111111111111".into(),
            Arc::new(TestSink),
            Arc::default(),
        );
        let offer = call_message::Offer {
            id: Some(9_000_000_000_000_000_000u64),
            r#type: Some(call_message::offer::Type::OfferAudioCall as i32),
            ..Default::default()
        };
        let server_ts = 1_750_000_000_000i64;
        let msg = store
            .transaction(|conn| {
                let dao = ChatDao::new(conn);
                let ev = proc
                    .record_call_offer(
                        &dao,
                        &offer,
                        "22222222-2222-2222-2222-222222222222",
                        None,
                        Some(server_ts),
                        server_ts + 500,
                    )?
                    .unwrap();
                dao.message(ev.message_id)
            })
            .unwrap()
            .unwrap();
        assert_eq!(msg.sent_at, server_ts);
        drop(proc);
        drop(store);
        cleanup(&path);
    }

    #[test]
    fn apply_timer_ignores_deletes_and_stale_versions() {
        let (store, path) = temp_store("timer");
        store
            .transaction(|conn| {
                let dao = ChatDao::new(conn);
                let rid = dao.insert_recipient(&RecipientRow {
                    id: 0,
                    aci: Some("22222222-2222-2222-2222-222222222222".into()),
                    pni: None,
                    e164: None,
                    name: None,
                    profile_name: Some("Alice".into()),
                    profile_key: None,
                    profile_fetched_at: 0,
                    expire_timer_version: 3,
                })?;
                let tid = dao.insert_thread(&ThreadRow {
                    id: 0,
                    recipient_id: Some(rid),
                    group_id: None,
                    group_master_key: None,
                    title: None,
                    last_message_at: 0,
                    snippet: None,
                    unread: 0,
                    expire_timer: 3600,
                    group_revision: -1,
                    can_edit: false,
                    muted: false,
                    pinned: false,
                    blocked: false,
                    archived: false,
                })?;

                // Delete-for-everyone without expire_timer must not zero the thread timer.
                let delete_msg = DataMessage {
                    delete: Some(data_message::Delete {
                        target_sent_timestamp: Some(12345),
                    }),
                    ..Default::default()
                };
                apply_timer(&dao, tid, &delete_msg, false)?;
                assert_eq!(dao.thread(tid)?.unwrap().expire_timer, 3600);

                // Older expire_timer_version must be ignored.
                let stale = DataMessage {
                    flags: Some(FLAG_TIMER_UPDATE),
                    expire_timer: Some(0),
                    expire_timer_version: Some(2),
                    ..Default::default()
                };
                apply_timer(&dao, tid, &stale, false)?;
                assert_eq!(dao.thread(tid)?.unwrap().expire_timer, 3600);

                // Newer expire_timer_version applies cleanly and bumps stored version.
                let fresh = DataMessage {
                    flags: Some(FLAG_TIMER_UPDATE),
                    expire_timer: Some(86_400),
                    expire_timer_version: Some(4),
                    ..Default::default()
                };
                apply_timer(&dao, tid, &fresh, false)?;
                assert_eq!(dao.thread(tid)?.unwrap().expire_timer, 86_400);
                assert_eq!(dao.recipient(rid)?.unwrap().expire_timer_version, 4);
                Ok(())
            })
            .unwrap();
        drop(store);
        cleanup(&path);
    }

    const SELF: &str = "11111111-1111-1111-1111-111111111111";
    const ALICE: &str = "22222222-2222-2222-2222-222222222222";
    const BOB: &str = "33333333-3333-3333-3333-333333333333";

    fn in_group(at: u64, message: DataMessage) -> DataMessage {
        DataMessage {
            timestamp: Some(at),
            group_v2: Some(GroupContextV2 {
                master_key: Some(vec![7; 32]),
                ..Default::default()
            }),
            ..message
        }
    }

    fn received(message: DataMessage) -> Content {
        Content {
            content: Some(content::Content::DataMessage(message)),
            ..Default::default()
        }
    }

    fn vote(at: u64, target: u64, positions: &[u32], count: u32) -> DataMessage {
        let author = parse_service_id(Some(ALICE), None).unwrap();
        in_group(
            at,
            DataMessage {
                poll_vote: Some(data_message::PollVote {
                    target_author_aci_binary: Some(author.service_id_binary()),
                    target_sent_timestamp: Some(target),
                    option_indexes: positions.to_vec(),
                    vote_count: Some(count),
                }),
                ..Default::default()
            },
        )
    }

    fn end(at: u64, target: u64) -> DataMessage {
        in_group(
            at,
            DataMessage {
                poll_terminate: Some(data_message::PollTerminate {
                    target_sent_timestamp: Some(target),
                }),
                ..Default::default()
            },
        )
    }

    #[test]
    fn group_poll_takes_votes_until_its_author_ends_it() {
        let (store, path) = temp_store("poll");
        let proc = EnvelopeProcessor::new(
            store.clone(),
            SELF.into(),
            Arc::new(TestSink),
            Arc::default(),
        );
        let create = in_group(
            1000,
            DataMessage {
                body: Some("When?".into()),
                poll_create: Some(data_message::PollCreate {
                    question: Some("When?".into()),
                    allow_multiple: Some(false),
                    options: vec!["Friday".into(), "Saturday".into()],
                }),
                ..Default::default()
            },
        );
        let new = proc
            .process(&received(create), ALICE, None)
            .unwrap()
            .unwrap();
        assert_eq!(new.body, "Poll: When?");
        let poll = || {
            store
                .with_conn(|c| ChatDao::new(c).poll(new.message_id))
                .unwrap()
        };
        let chosen = |voter_id: i64| {
            poll()
                .unwrap()
                .votes
                .into_iter()
                .find(|v| v.voter_id == voter_id)
                .map(|v| v.positions)
        };

        let from = |aci: &str, message: DataMessage| {
            let filed = proc.process(&received(message), aci, None).unwrap();
            assert!(filed.is_none(), "votes and endings raise no notification");
        };
        from(BOB, vote(1001, 1000, &[1], 1));
        let bob = store
            .with_conn(|c| ChatDao::new(c).recipient_by_aci(BOB))
            .unwrap()
            .unwrap()
            .id;
        assert_eq!(chosen(bob), Some(vec![1]));
        from(BOB, vote(1003, 1000, &[0], 3));
        from(BOB, vote(1002, 1000, &[1], 2)); // older, arrived late
        from(BOB, vote(1004, 1000, &[0, 1], 4)); // two choices where one is allowed
        from(BOB, vote(1005, 1000, &[2], 5)); // no such option
        assert_eq!(chosen(bob), Some(vec![0]));
        from(BOB, vote(1006, 1000, &[], 6));
        assert_eq!(chosen(bob), Some(vec![]));

        // Voted on the phone, so it reaches this device as a transcript.
        let transcript = Content {
            content: Some(content::Content::SyncMessage(
                still_signal::proto::signalservice::SyncMessage {
                    content: Some(sync_message::Content::Sent(sync_message::Sent {
                        timestamp: Some(1007),
                        message: Some(vote(1007, 1000, &[1], 1)),
                        ..Default::default()
                    })),
                    ..Default::default()
                },
            )),
            ..Default::default()
        };
        proc.process(&transcript, SELF, None).unwrap();
        assert_eq!(poll().unwrap().own_vote().unwrap().positions, [1]);

        from(BOB, end(1008, 1000));
        assert!(!poll().unwrap().ended, "only its author may end a poll");
        from(ALICE, end(1009, 1000));
        assert!(poll().unwrap().ended);
        from(BOB, vote(1010, 1000, &[1], 7));
        assert_eq!(chosen(bob), Some(vec![]));

        let (thread, last) = store
            .with_conn(|c| {
                let dao = ChatDao::new(c);
                let thread = dao.thread(new.thread_id)?.unwrap();
                let last = dao.last_message(new.thread_id)?.unwrap();
                Ok((thread, last))
            })
            .unwrap();
        assert_eq!(thread.snippet.as_deref(), Some("Poll ended: When?"));
        assert_eq!(last.kind, MESSAGE_KIND_EVENT);

        // With the event gone the poll is the last message again.
        proc.delete_locally(last.id).unwrap();
        let thread = store
            .with_conn(|c| ChatDao::new(c).thread(new.thread_id))
            .unwrap()
            .unwrap();
        assert_eq!(thread.snippet.as_deref(), Some("Poll: When?"));

        proc.delete_locally(new.message_id).unwrap();
        assert_eq!(poll(), None);
        drop(proc);
        drop(store);
        cleanup(&path);
    }

    #[test]
    fn a_vote_that_was_not_sent_is_put_back_unless_a_newer_one_exists() {
        let (store, path) = temp_store("poll_undo");
        store
            .transaction(|conn| {
                let dao = ChatDao::new(conn);
                dao.insert_poll(&PollRow {
                    message_id: 1,
                    question: "When?".into(),
                    allow_multiple: true,
                    ended: false,
                    options: vec!["a".into(), "b".into()],
                    votes: Vec::new(),
                })?;
                let own = |count, positions: &[u32]| PollVoteRow {
                    voter_id: 0,
                    vote_count: count,
                    positions: positions.to_vec(),
                };
                dao.put_poll_vote(1, &own(1, &[0]))?;
                dao.put_poll_vote(1, &own(2, &[0, 1]))?;
                dao.undo_own_poll_vote(1, 1, &[])?;
                assert_eq!(dao.poll(1)?.unwrap().own_vote(), Some(&own(2, &[0, 1])));
                dao.undo_own_poll_vote(1, 2, &[0])?;
                assert_eq!(dao.poll(1)?.unwrap().own_vote(), Some(&own(2, &[0])));
                Ok(())
            })
            .unwrap();
        drop(store);
        cleanup(&path);
    }

    fn processor(store: &StillStore) -> EnvelopeProcessor {
        EnvelopeProcessor::new(
            store.clone(),
            SELF.into(),
            Arc::new(TestSink),
            Arc::default(),
        )
    }

    fn style(start: u32, length: u32, style: TextStyle) -> BodyRange {
        BodyRange {
            start: Some(start),
            length: Some(length),
            associated_value: Some(body_range::AssociatedValue::Style(style as i32)),
        }
    }

    #[test]
    fn styles_previews_and_contacts_are_kept_beside_the_text() {
        let (store, path) = temp_store("extras");
        let proc = processor(&store);
        let text = DataMessage {
            timestamp: Some(1000),
            body: Some("Read this: https://example.org".into()),
            body_ranges: vec![
                style(0, 4, TextStyle::Bold),
                style(5, 4, TextStyle::Spoiler),
            ],
            preview: vec![Preview {
                url: Some("https://example.org".into()),
                title: Some("Example".into()),
                description: Some("A page".into()),
                ..Default::default()
            }],
            ..Default::default()
        };
        let new = proc.process(&received(text), ALICE, None).unwrap().unwrap();
        let card = DataMessage {
            timestamp: Some(1001),
            contact: vec![data_message::Contact {
                name: Some(data_message::contact::Name {
                    given_name: Some("Ada".into()),
                    family_name: Some("Lovelace".into()),
                    ..Default::default()
                }),
                number: vec![data_message::contact::Phone {
                    value: Some("+49 170 1234567".into()),
                    ..Default::default()
                }],
                ..Default::default()
            }],
            ..Default::default()
        };
        proc.process(&received(card), ALICE, None).unwrap().unwrap();

        store
            .with_conn(|c| {
                let dao = ChatDao::new(c);
                let message = dao.message(new.message_id)?.unwrap();
                // The title stays out of the text now that the preview is kept apart.
                assert_eq!(
                    message.body.as_deref(),
                    Some("Read this: https://example.org")
                );
                assert_eq!(
                    dao.body_styles_for_thread(new.thread_id)?,
                    vec![(new.message_id, 0, 4, 1), (new.message_id, 5, 4, 3)]
                );
                let previews = dao.link_previews_for_thread(new.thread_id)?;
                assert_eq!(previews[0].title.as_deref(), Some("Example"));
                assert_eq!(previews[0].description.as_deref(), Some("A page"));
                let contacts = dao.shared_contacts_for_thread(new.thread_id)?;
                assert_eq!(contacts[0].name, "Ada Lovelace");
                assert_eq!(contacts[0].numbers, vec!["+49 170 1234567".to_string()]);
                Ok(())
            })
            .unwrap();
        drop(store);
        cleanup(&path);
    }

    #[test]
    fn a_view_once_photo_is_kept_until_it_is_opened_on_another_device() {
        let (store, path) = temp_store("view_once");
        let proc = processor(&store);
        let photo = DataMessage {
            timestamp: Some(2000),
            is_view_once: Some(true),
            attachments: vec![AttachmentPointer {
                content_type: Some("image/jpeg".into()),
                ..Default::default()
            }],
            ..Default::default()
        };
        let new = proc
            .process(&received(photo), ALICE, None)
            .unwrap()
            .unwrap();
        let state = || {
            store
                .with_conn(|c| {
                    let dao = ChatDao::new(c);
                    Ok((
                        dao.view_once(new.message_id)?,
                        dao.attachments_of(new.message_id)?.len(),
                    ))
                })
                .unwrap()
        };
        assert_eq!(state(), (Some(false), 1));

        let opened = Content {
            content: Some(content::Content::SyncMessage(SyncMessage {
                content: Some(sync_message::Content::ViewOnceOpen(
                    sync_message::ViewOnceOpen {
                        sender_aci: Some(ALICE.into()),
                        timestamp: Some(2000),
                        ..Default::default()
                    },
                )),
                ..Default::default()
            })),
            ..Default::default()
        };
        proc.process(&opened, SELF, None).unwrap();
        assert_eq!(state(), (Some(true), 0));
        drop(store);
        cleanup(&path);
    }

    #[test]
    fn receipts_note_who_got_and_read_a_message() {
        let (store, path) = temp_store("receipts");
        let proc = processor(&store);
        let sent = Content {
            content: Some(content::Content::SyncMessage(SyncMessage {
                content: Some(sync_message::Content::Sent(sync_message::Sent {
                    destination_service_id: Some(ALICE.into()),
                    timestamp: Some(3000),
                    message: Some(DataMessage {
                        timestamp: Some(3000),
                        body: Some("Hello".into()),
                        ..Default::default()
                    }),
                    unidentified_status: vec![sync_message::sent::UnidentifiedDeliveryStatus {
                        destination_service_id: Some(ALICE.into()),
                        ..Default::default()
                    }],
                    ..Default::default()
                })),
                ..Default::default()
            })),
            ..Default::default()
        };
        proc.process(&sent, SELF, None).unwrap();
        let receipt = |kind: receipt_message::Type| Content {
            content: Some(content::Content::ReceiptMessage(ReceiptMessage {
                r#type: Some(kind as i32),
                timestamp: vec![3000],
            })),
            ..Default::default()
        };
        let receipts = || {
            store
                .with_conn(|c| {
                    let dao = ChatDao::new(c);
                    let message = dao.message_by(3000, None)?.unwrap();
                    dao.receipts(message.id)
                })
                .unwrap()
        };
        assert_eq!(receipts().len(), 1);
        assert_eq!(receipts()[0].delivered_at, None);

        proc.process_with_timestamp(
            &receipt(receipt_message::Type::Delivery),
            ALICE,
            None,
            Some(3100),
        )
        .unwrap();
        proc.process_with_timestamp(
            &receipt(receipt_message::Type::Read),
            ALICE,
            None,
            Some(3200),
        )
        .unwrap();
        let r = &receipts()[0];
        assert_eq!(r.delivered_at, Some(3100));
        assert_eq!(r.read_at, Some(3200));
        drop(store);
        cleanup(&path);
    }

    #[test]
    fn strangers_start_message_requests_until_accepted() {
        let (store, path) = temp_store("requests");
        let proc = EnvelopeProcessor::new(
            store.clone(),
            SELF.into(),
            Arc::new(TestSink),
            Arc::default(),
        );
        const CAROL: &str = "44444444-4444-4444-4444-444444444444";
        const DAVE: &str = "55555555-5555-5555-5555-555555555555";
        let text = |ts: u64| DataMessage {
            timestamp: Some(ts),
            body: Some(format!("Hello {ts}")),
            ..Default::default()
        };
        let request_of = |aci: &str| {
            store
                .with_conn(|c| {
                    let dao = ChatDao::new(c);
                    let rid = dao.recipient_by_aci(aci)?.unwrap().id;
                    let tid = dao.thread_by_recipient(rid)?.unwrap().id;
                    Ok((tid, dao.is_request(tid)?))
                })
                .unwrap()
        };
        // Bob is among the contacts: no request.
        store
            .transaction(|c| {
                let dao = ChatDao::new(c);
                let rid = proc.upsert_recipient(&dao, BOB, None)?;
                dao.set_recipient_name(rid, Some("Bob"))
            })
            .unwrap();
        proc.process(&received(text(1000)), BOB, None)
            .unwrap()
            .unwrap();
        assert!(!request_of(BOB).1);

        // Alice is not: her conversation is a request, and stays one as she writes more.
        proc.process(&received(text(1001)), ALICE, None)
            .unwrap()
            .unwrap();
        proc.process(&received(text(1002)), ALICE, None)
            .unwrap()
            .unwrap();
        let (alice_thread, open) = request_of(ALICE);
        assert!(open);

        // Accepted on the phone.
        let answer = |aci: &str, kind: sync_message::message_request_response::Type| Content {
            content: Some(content::Content::SyncMessage(SyncMessage {
                content: Some(sync_message::Content::MessageRequestResponse(
                    sync_message::MessageRequestResponse {
                        thread_aci: Some(aci.into()),
                        r#type: Some(kind as i32),
                        ..Default::default()
                    },
                )),
                ..Default::default()
            })),
            ..Default::default()
        };
        use sync_message::message_request_response::Type;
        proc.process(&answer(ALICE, Type::Accept), SELF, None)
            .unwrap();
        assert_eq!(request_of(ALICE), (alice_thread, false));

        // Carol's request is answered on the phone by blocking and deleting.
        proc.process(&received(text(1003)), CAROL, None)
            .unwrap()
            .unwrap();
        let (carol_thread, _) = request_of(CAROL);
        proc.process(&answer(CAROL, Type::BlockAndDelete), SELF, None)
            .unwrap();
        let carol = store
            .with_conn(|c| ChatDao::new(c).thread(carol_thread))
            .unwrap()
            .unwrap();
        assert!(carol.blocked);
        assert_eq!(request_of(CAROL), (carol_thread, false));
        assert!(
            store
                .with_conn(|c| ChatDao::new(c).messages(carol_thread, 10))
                .unwrap()
                .is_empty()
        );

        // Writing to someone from the phone accepts them.
        proc.process(&received(text(1004)), DAVE, None)
            .unwrap()
            .unwrap();
        let transcript = Content {
            content: Some(content::Content::SyncMessage(SyncMessage {
                content: Some(sync_message::Content::Sent(sync_message::Sent {
                    timestamp: Some(1005),
                    destination_service_id: Some(DAVE.into()),
                    message: Some(text(1005)),
                    ..Default::default()
                })),
                ..Default::default()
            })),
            ..Default::default()
        };
        proc.process(&transcript, SELF, None).unwrap();
        assert!(!request_of(DAVE).1);

        // With "block unknown" on, a stranger's messages and calls leave no trace.
        store
            .with_conn(|c| {
                still_store::account::AccountDao::new(c)
                    .put_str(still_store::account::keys::SETTING_BLOCK_UNKNOWN, "true")
            })
            .unwrap();
        const ERIN: &str = "66666666-6666-6666-6666-666666666666";
        assert!(
            proc.process(&received(text(1006)), ERIN, None)
                .unwrap()
                .is_none()
        );
        let offer = call_message::Offer {
            id: Some(7),
            r#type: Some(call_message::offer::Type::OfferAudioCall as i32),
            ..Default::default()
        };
        let call = store
            .transaction(|c| {
                proc.record_call_offer(&ChatDao::new(c), &offer, ERIN, None, Some(1007), 1008)
            })
            .unwrap();
        assert!(call.is_none());
        let erin_thread = store
            .with_conn(|c| {
                let dao = ChatDao::new(c);
                let rid = dao.recipient_by_aci(ERIN)?.unwrap().id;
                dao.thread_by_recipient(rid)
            })
            .unwrap();
        assert!(erin_thread.is_none());
        // Those accepted still get through.
        assert!(
            proc.process(&received(text(1009)), ALICE, None)
                .unwrap()
                .is_some()
        );

        drop(proc);
        drop(store);
        cleanup(&path);
    }

    #[test]
    fn the_conversation_list_knows_who_wrote_last_in_a_group() {
        let (store, path) = temp_store("last_sender");
        let proc = EnvelopeProcessor::new(
            store.clone(),
            SELF.into(),
            Arc::new(TestSink),
            Arc::default(),
        );
        store
            .transaction(|c| {
                let dao = ChatDao::new(c);
                let rid = proc.upsert_recipient(&dao, ALICE, None)?;
                dao.set_recipient_name(rid, Some("Alice Smith"))
            })
            .unwrap();
        let hello = DataMessage {
            body: Some("Hello all".into()),
            ..Default::default()
        };
        let new = proc
            .process(&received(in_group(1000, hello)), ALICE, None)
            .unwrap()
            .unwrap();
        let last = || {
            store
                .with_conn(|c| ChatDao::new(c).thread_summary(new.thread_id))
                .unwrap()
                .unwrap()
                .last_sender
        };
        assert_eq!(last().as_deref(), Some("Alice Smith"));
        proc.outgoing(new.thread_id, Some("Hi Alice"), None, None, None)
            .unwrap();
        assert_eq!(last().as_deref(), Some(""));
        drop(proc);
        drop(store);
        cleanup(&path);
    }
}
