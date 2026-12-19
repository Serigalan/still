//! The engine's side of the account's own profile and username.

use still_signal::profile::UsernameProblem;

use super::StillEngine;
use crate::directory::{ProfileSave, UsernameOutcome};

/// The account's profile, as the profile screen shows it.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Profile {
    pub given_name: String,
    pub family_name: String,
    pub about: String,
    pub username: Option<String>,
    pub has_avatar: bool,
}

/// How a profile change went.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum ProfileResult {
    Done,
    /// The username is set: this one.
    Username(String),
    Invalid,
    Taken,
    TooMany,
    /// No connection, or Signal failed.
    Failed,
}

impl StillEngine {
    /// Reads the account's profile from Signal. Waits for the server; `None` without connection.
    pub fn own_profile(&self) -> Option<Profile> {
        let sess = self.running_session()?;
        self.runtime.block_on(async move {
            let ws = sess.receive_loop.active_connection().await?;
            match sess.directory.own_profile(&ws).await {
                Ok((p, username)) => Some(Profile {
                    given_name: p.given_name,
                    family_name: p.family_name,
                    about: p.about,
                    username,
                    has_avatar: p.has_avatar,
                }),
                Err(e) => {
                    log::warn!("profile not read: {e}");
                    None
                }
            }
        })
    }

    /// Saves the account's name and "About". Waits for the server.
    pub fn save_profile(&self, given_name: &str, family_name: &str, about: &str) -> ProfileResult {
        if given_name.trim().is_empty() {
            return ProfileResult::Invalid;
        }
        let Some(sess) = self.running_session() else {
            return ProfileResult::Failed;
        };
        let next = ProfileSave {
            given_name: given_name.to_owned(),
            family_name: family_name.to_owned(),
            about: about.to_owned(),
        };
        let events = std::sync::Arc::clone(&self.events);
        let result = self.runtime.block_on(async move {
            let Some(ws) = sess.receive_loop.active_connection().await else {
                return ProfileResult::Failed;
            };
            match sess
                .directory
                .save_own_profile(&ws, &sess.send_queue, &next)
                .await
            {
                Ok(()) => ProfileResult::Done,
                Err(e) => {
                    log::warn!("profile not saved: {e}");
                    ProfileResult::Failed
                }
            }
        });
        events.on_data_changed();
        result
    }

    /// Sets the username: `nickname` and, if given, the number after the dot. Waits for the server.
    pub fn set_username(&self, nickname: &str, number: &str) -> ProfileResult {
        let Some(sess) = self.running_session() else {
            return ProfileResult::Failed;
        };
        let nickname = nickname.trim().to_owned();
        let number = number.trim().to_owned();
        self.runtime.block_on(async move {
            let Some(ws) = sess.receive_loop.active_connection().await else {
                return ProfileResult::Failed;
            };
            let number = (!number.is_empty()).then_some(number.as_str());
            match sess
                .directory
                .set_own_username(&ws, &sess.send_queue, &nickname, number)
                .await
            {
                Ok(UsernameOutcome::Set(name)) => ProfileResult::Username(name),
                Ok(UsernameOutcome::Problem(UsernameProblem::Invalid)) => ProfileResult::Invalid,
                Ok(UsernameOutcome::Problem(UsernameProblem::Taken)) => ProfileResult::Taken,
                Ok(UsernameOutcome::Problem(UsernameProblem::TooMany)) => ProfileResult::TooMany,
                Err(e) => {
                    log::warn!("username not set: {e}");
                    ProfileResult::Failed
                }
            }
        })
    }

    /// Removes the username. Waits for the server.
    pub fn delete_username(&self) -> ProfileResult {
        let Some(sess) = self.running_session() else {
            return ProfileResult::Failed;
        };
        self.runtime.block_on(async move {
            let Some(ws) = sess.receive_loop.active_connection().await else {
                return ProfileResult::Failed;
            };
            match sess
                .directory
                .remove_own_username(&ws, &sess.send_queue)
                .await
            {
                Ok(()) => ProfileResult::Done,
                Err(e) => {
                    log::warn!("username not removed: {e}");
                    ProfileResult::Failed
                }
            }
        })
    }
}
