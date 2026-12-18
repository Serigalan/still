//! Text styles in messages: bold, italic, strikethrough, monospace and spoilers.
//!
//! Signal sends them as body ranges next to the mentions, counted in UTF-16 code units of the
//! body as sent. Still writes the names of mentioned people into the body it stores, which moves
//! everything after a mention, so the styles are moved along with it.

/// A style over part of a stored body, in UTF-16 code units of that body.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct StyleSpan {
    pub start: u32,
    pub length: u32,
    pub style: TextStyle,
}

/// The styles Signal knows, numbered as in its protocol and its backups.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum TextStyle {
    Bold = 1,
    Italic = 2,
    Spoiler = 3,
    Strikethrough = 4,
    Monospace = 5,
}

impl TextStyle {
    pub fn from_proto(value: i32) -> Option<Self> {
        Some(match value {
            1 => Self::Bold,
            2 => Self::Italic,
            3 => Self::Spoiler,
            4 => Self::Strikethrough,
            5 => Self::Monospace,
            _ => return None,
        })
    }
}

/// A mention as it arrives: where its placeholder is, and the name to show there.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct MentionAt {
    pub start: usize,
    pub length: usize,
    pub name: String,
}

/// A style as it arrives, before mentions are written in.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct StyleAt {
    pub start: usize,
    pub length: usize,
    pub style: TextStyle,
}

/// Writes `@name` in place of each mention and moves the styles to match.
///
/// Ranges outside the body are dropped, as are mentions that overlap one written in before them.
/// A style that starts or ends inside a mention takes in the whole name.
pub fn render(body: &str, mentions: &[MentionAt], styles: &[StyleAt]) -> (String, Vec<StyleSpan>) {
    let utf16: Vec<u16> = body.encode_utf16().collect();
    let len = utf16.len();

    let mut mentions: Vec<&MentionAt> = mentions
        .iter()
        .filter(|m| m.start.saturating_add(m.length) <= len)
        .collect();
    mentions.sort_by_key(|m| m.start);

    let mut out: Vec<u16> = Vec::with_capacity(len);
    // Where each position of the body as sent ends up; one more entry than code units, for the end.
    let mut start_of = vec![0u32; len + 1];
    let mut end_of = vec![0u32; len + 1];
    let mut at = 0usize;
    for m in mentions {
        if m.start < at {
            continue;
        }
        while at < m.start {
            start_of[at] = out.len() as u32;
            end_of[at] = out.len() as u32;
            out.push(utf16[at]);
            at += 1;
        }
        let name_start = out.len() as u32;
        out.extend(format!("@{}", m.name).encode_utf16());
        let name_end = out.len() as u32;
        start_of[at] = name_start;
        end_of[at] = name_start;
        for inside in at + 1..at + m.length {
            start_of[inside] = name_start;
            end_of[inside] = name_end;
        }
        at += m.length;
    }
    while at < len {
        start_of[at] = out.len() as u32;
        end_of[at] = out.len() as u32;
        out.push(utf16[at]);
        at += 1;
    }
    start_of[len] = out.len() as u32;
    end_of[len] = out.len() as u32;

    let mut spans: Vec<StyleSpan> = styles
        .iter()
        .filter_map(|s| {
            let end = s.start.checked_add(s.length)?;
            if s.length == 0 || end > len {
                return None;
            }
            let start = start_of[s.start];
            let end = end_of[end];
            (end > start).then_some(StyleSpan {
                start,
                length: end - start,
                style: s.style,
            })
        })
        .collect();
    spans.sort_by_key(|s| (s.start, s.length));
    spans.dedup();
    (String::from_utf16_lossy(&out), spans)
}

/// Stores spans as text, `start:length:style` separated by commas, for the platform to read.
pub fn encode(spans: &[StyleSpan]) -> String {
    spans
        .iter()
        .map(|s| format!("{}:{}:{}", s.start, s.length, s.style as i32))
        .collect::<Vec<_>>()
        .join(",")
}

#[cfg(test)]
mod tests {
    use super::*;

    fn style(start: usize, length: usize, style: TextStyle) -> StyleAt {
        StyleAt {
            start,
            length,
            style,
        }
    }

    #[test]
    fn styles_stay_where_they_are_without_mentions() {
        let (text, spans) = render("a bold word", &[], &[style(2, 4, TextStyle::Bold)]);
        assert_eq!(text, "a bold word");
        assert_eq!(
            spans,
            vec![StyleSpan {
                start: 2,
                length: 4,
                style: TextStyle::Bold
            }]
        );
    }

    #[test]
    fn styles_after_a_mention_move_by_the_length_of_the_name() {
        // "\u{FFFC} look here": the placeholder becomes "@Ada", three code units longer.
        let body = "\u{FFFC} look here";
        let mention = MentionAt {
            start: 0,
            length: 1,
            name: "Ada".into(),
        };
        let (text, spans) = render(body, &[mention], &[style(7, 4, TextStyle::Italic)]);
        assert_eq!(text, "@Ada look here");
        let s = spans[0];
        assert_eq!(
            &text[s.start as usize..(s.start + s.length) as usize],
            "here"
        );
    }

    #[test]
    fn a_style_over_a_mention_covers_the_whole_name() {
        let body = "hi \u{FFFC}!";
        let mention = MentionAt {
            start: 3,
            length: 1,
            name: "Ada Lovelace".into(),
        };
        let (text, spans) = render(body, &[mention], &[style(3, 1, TextStyle::Bold)]);
        assert_eq!(text, "hi @Ada Lovelace!");
        let s = spans[0];
        assert_eq!(
            &text[s.start as usize..(s.start + s.length) as usize],
            "@Ada Lovelace"
        );
    }

    #[test]
    fn offsets_count_utf16_code_units() {
        // The emoji takes two code units; the spoiler covers "secret".
        let body = "😀 secret";
        let (text, spans) = render(body, &[], &[style(3, 6, TextStyle::Spoiler)]);
        let utf16: Vec<u16> = text.encode_utf16().collect();
        let s = spans[0];
        assert_eq!(
            String::from_utf16_lossy(&utf16[s.start as usize..(s.start + s.length) as usize]),
            "secret"
        );
    }

    #[test]
    fn ranges_outside_the_body_are_dropped() {
        let (_, spans) = render(
            "short",
            &[],
            &[style(3, 10, TextStyle::Bold), style(1, 0, TextStyle::Bold)],
        );
        assert!(spans.is_empty());
    }

    #[test]
    fn spans_are_written_as_text() {
        let spans = [
            StyleSpan {
                start: 0,
                length: 3,
                style: TextStyle::Bold,
            },
            StyleSpan {
                start: 5,
                length: 2,
                style: TextStyle::Spoiler,
            },
        ];
        assert_eq!(encode(&spans), "0:3:1,5:2:3");
    }
}
