//! What Still keeps of a group beyond its name, timer and members: description, who is admin,
//! "only admins send", the link, invitations, join requests, and where this account stands.

use rusqlite::{Connection, OptionalExtension, params};

use crate::Result;

/// Where this account stands in a group.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub enum GroupSelf {
    #[default]
    Member,
    /// Invited by someone, not yet accepted.
    Invited,
    /// Asked to join by link; an admin has not answered.
    Requested,
    /// Not in the group, or no longer.
    Gone,
}

impl GroupSelf {
    fn from_i32(v: i32) -> Self {
        match v {
            1 => Self::Invited,
            2 => Self::Requested,
            3 => Self::Gone,
            _ => Self::Member,
        }
    }

    fn as_i32(self) -> i32 {
        match self {
            Self::Member => 0,
            Self::Invited => 1,
            Self::Requested => 2,
            Self::Gone => 3,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct GroupInfoRow {
    pub description: Option<String>,
    pub announcements_only: bool,
    pub link_password: Option<Vec<u8>>,
    pub access_attributes: i32,
    pub access_members: i32,
    pub access_link: i32,
    pub self_admin: bool,
    pub self_state: GroupSelf,
    /// Recipient who invited this account, while invited.
    pub invited_by: Option<i64>,
}

/// Someone invited, or asking to join.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct PendingRow {
    pub recipient_id: i64,
    pub name: Option<String>,
    pub requesting: bool,
    pub added_by: Option<i64>,
    pub at: i64,
}

pub struct GroupDao<'a> {
    conn: &'a Connection,
}

impl<'a> GroupDao<'a> {
    pub fn new(conn: &'a Connection) -> Self {
        Self { conn }
    }

    pub fn info(&self, thread_id: i64) -> Result<Option<GroupInfoRow>> {
        Ok(self
            .conn
            .query_row(
                "SELECT description, announcementsOnly, linkPassword, accessAttributes,
                        accessMembers, accessLink, selfAdmin, selfState, invitedBy
                 FROM group_info WHERE threadId = ?1",
                [thread_id],
                |r| {
                    Ok(GroupInfoRow {
                        description: r.get(0)?,
                        announcements_only: r.get::<_, i32>(1)? != 0,
                        link_password: r.get(2)?,
                        access_attributes: r.get(3)?,
                        access_members: r.get(4)?,
                        access_link: r.get(5)?,
                        self_admin: r.get::<_, i32>(6)? != 0,
                        self_state: GroupSelf::from_i32(r.get(7)?),
                        invited_by: r.get(8)?,
                    })
                },
            )
            .optional()?)
    }

    pub fn put_info(&self, thread_id: i64, info: &GroupInfoRow) -> Result<()> {
        self.conn.execute(
            "INSERT OR REPLACE INTO group_info (threadId, description, announcementsOnly,
                 linkPassword, accessAttributes, accessMembers, accessLink, selfAdmin, selfState,
                 invitedBy)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10)",
            params![
                thread_id,
                info.description,
                info.announcements_only as i32,
                info.link_password,
                info.access_attributes,
                info.access_members,
                info.access_link,
                info.self_admin as i32,
                info.self_state.as_i32(),
                info.invited_by,
            ],
        )?;
        Ok(())
    }

    /// Records only where this account stands, keeping the rest.
    pub fn set_self_state(&self, thread_id: i64, state: GroupSelf) -> Result<()> {
        let mut info = self.info(thread_id)?.unwrap_or_default();
        info.self_state = state;
        if state != GroupSelf::Invited {
            info.invited_by = None;
        }
        if state != GroupSelf::Member {
            info.self_admin = false;
        }
        self.put_info(thread_id, &info)
    }

    pub fn set_admins(&self, thread_id: i64, recipient_ids: &[i64]) -> Result<()> {
        self.conn
            .execute("DELETE FROM group_admin WHERE threadId = ?1", [thread_id])?;
        let mut stmt = self
            .conn
            .prepare("INSERT OR IGNORE INTO group_admin (threadId, recipientId) VALUES (?1, ?2)")?;
        for &rid in recipient_ids {
            stmt.execute(params![thread_id, rid])?;
        }
        Ok(())
    }

    pub fn admins(&self, thread_id: i64) -> Result<Vec<i64>> {
        let mut stmt = self
            .conn
            .prepare("SELECT recipientId FROM group_admin WHERE threadId = ?1")?;
        let rows = stmt
            .query_map([thread_id], |r| r.get(0))?
            .collect::<std::result::Result<Vec<i64>, _>>()?;
        Ok(rows)
    }

    pub fn set_pending(&self, thread_id: i64, rows: &[PendingRow]) -> Result<()> {
        self.conn
            .execute("DELETE FROM group_pending WHERE threadId = ?1", [thread_id])?;
        let mut stmt = self.conn.prepare(
            "INSERT OR REPLACE INTO group_pending (threadId, recipientId, requesting, addedBy, at)
             VALUES (?1, ?2, ?3, ?4, ?5)",
        )?;
        for p in rows {
            stmt.execute(params![
                thread_id,
                p.recipient_id,
                p.requesting as i32,
                p.added_by,
                p.at
            ])?;
        }
        Ok(())
    }

    /// Invited people and those asking to join, oldest first, each with the name the app shows.
    pub fn pending(&self, thread_id: i64) -> Result<Vec<PendingRow>> {
        let mut stmt = self.conn.prepare(
            "SELECT p.recipientId, COALESCE(r.name, r.profileName, r.e164), p.requesting,
                    p.addedBy, p.at
             FROM group_pending p
             LEFT JOIN recipient r ON r.id = p.recipientId
             WHERE p.threadId = ?1
             ORDER BY p.at, p.recipientId",
        )?;
        let rows = stmt
            .query_map([thread_id], |r| {
                Ok(PendingRow {
                    recipient_id: r.get(0)?,
                    name: r.get(1)?,
                    requesting: r.get::<_, i32>(2)? != 0,
                    added_by: r.get(3)?,
                    at: r.get(4)?,
                })
            })?
            .collect::<std::result::Result<Vec<_>, _>>()?;
        Ok(rows)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::schema::ensure_schema;

    #[test]
    fn group_details_are_kept_and_replaced() {
        let conn = Connection::open_in_memory().unwrap();
        ensure_schema(&conn).unwrap();
        let dao = GroupDao::new(&conn);
        assert_eq!(dao.info(5).unwrap(), None);

        let info = GroupInfoRow {
            description: Some("Wandern am Sonntag".into()),
            announcements_only: true,
            link_password: Some(vec![1, 2, 3]),
            access_link: 3,
            self_admin: true,
            ..Default::default()
        };
        dao.put_info(5, &info).unwrap();
        assert_eq!(dao.info(5).unwrap(), Some(info.clone()));

        // Leaving keeps the description, but not the admin role.
        dao.set_self_state(5, GroupSelf::Gone).unwrap();
        let after = dao.info(5).unwrap().unwrap();
        assert_eq!(after.self_state, GroupSelf::Gone);
        assert!(!after.self_admin);
        assert_eq!(after.description, info.description);

        dao.set_admins(5, &[1, 2]).unwrap();
        dao.set_admins(5, &[2]).unwrap();
        assert_eq!(dao.admins(5).unwrap(), vec![2]);

        let ask = PendingRow {
            recipient_id: 9,
            name: None,
            requesting: true,
            added_by: None,
            at: 20,
        };
        let invite = PendingRow {
            recipient_id: 8,
            name: None,
            requesting: false,
            added_by: Some(2),
            at: 10,
        };
        dao.set_pending(5, &[ask.clone(), invite.clone()]).unwrap();
        assert_eq!(dao.pending(5).unwrap(), vec![invite, ask]);
        dao.set_pending(5, &[]).unwrap();
        assert!(dao.pending(5).unwrap().is_empty());
    }
}
