//! E07 stores ordinary Unicode Markdown. The learned language model is
//! used for paragraph breaks, sentence selection and requested continuation.
//! Rewriting sources never modifies the originals or an approved edition.
use crate::Result;
use serde_json::Value;
use std::{collections::{BTreeMap, BTreeSet}, fs, path::PathBuf};
use unicode_segmentation::UnicodeSegmentation;

fn field<'a>(item: &'a Value, name: &str) -> Option<&'a str> {
    item.get(name)?.as_str().map(str::trim).filter(|s| !s.is_empty())
}

fn sentence(body: &str) -> String {
    let mut chars = body.trim().chars();
    let Some(initial) = chars.next() else { return String::new() };
    let mut result = initial.to_uppercase().collect::<String>();
    result.push_str(chars.as_str());
    if !result.ends_with(['.', ',', '?', '!', '。', '！', '？', '…', '”', '»', '」']) { result.push('.'); }
    result
}

fn paragraph(row: &Value, dialogue: f64) -> Result<String> {
    if let Some(text) = row.as_str() { return Ok(text.trim().to_owned()); }
    if let Some(quote) = field(row, "quote") {
        let line = sentence(quote);
        return Ok(match field(row, "speaker") {
            Some(speaker) if dialogue >= 0.4 => format!("**{speaker}** — {line}"),
            Some(speaker) => format!("{speaker} said, “{line}”"),
            None => format!("“{line}”"),
        });
    }
    let mut pieces = Vec::new();
    if let Some(title) = field(row, "heading").or_else(|| field(row, "title")) {
        pieces.push(format!("## {title}"));
    }
    if let Some(text) = field(row, "body").or_else(|| field(row, "text")) {
        pieces.push(text.to_owned());
    }
    if let Some(action) = field(row, "action") {
        let who = field(row, "subject").or_else(|| field(row, "character")).unwrap_or("");
        let mut line = [who, action, field(row, "object").unwrap_or("")].into_iter()
            .filter(|s| !s.is_empty()).collect::<Vec<_>>().join(" ");
        if let Some(place) = field(row, "location") { line.push_str(&format!(" in {place}")); }
        if let Some(when) = field(row, "time") { line = format!("{when}, {line}"); }
        if let Some(outcome) = field(row, "consequence") { line.push_str(&format!(", so {outcome}")); }
        pieces.push(sentence(&line));
    }
    if let Some(lines) = row["paragraphs"].as_array() {
        for line in lines { pieces.push(paragraph(line, dialogue)?); }
    }
    if pieces.is_empty() { return Err("E07 needs a passage or an event with an action.".into()); }
    Ok(pieces.join("\n\n"))
}

// Match the longest approved correction at each position. Replacements never
// feed a second rule, and a word cannot be substituted inside another word.
fn revise(text: &str, knowledge: &Value, edition: &Value) -> Result<String> {
    let mut edits = BTreeMap::<char, BTreeMap<&str, &str>>::new();
    for rules in [&edition["replacements"], &knowledge["replacements"]] {
        if let Some(map) = rules.as_object() {
            for (from, to) in map {
                let key = from.chars().next().ok_or("E07 replacement has no source text")?;
                edits.entry(key).or_default().insert(from, to.as_str().ok_or("E07 replacement must be text")?);
            }
        }
    }
    if edits.is_empty() { return Ok(text.to_owned()); }
    let mut result = String::new();
    let mut end = 0;
    for (offset, ch) in text.char_indices() {
        if offset < end { continue; }
        let applies = |from: &str| {
            let at = &text[offset..];
            at.starts_with(from) &&
                !(ch.is_alphanumeric() && text[..offset].chars().next_back().is_some_and(char::is_alphanumeric)) &&
                !(from.chars().next_back().is_some_and(char::is_alphanumeric)
                    && at[from.len()..].chars().next().is_some_and(char::is_alphanumeric))
        };
        if let Some((from, to)) = edits.get(&ch).and_then(|rows|
            rows.iter().filter(|(from, _)| applies(from)).max_by_key(|(from, _)| from.len())) {
            result.push_str(to);
            end = offset + from.len();
        } else { result.push(ch); }
    }
    Ok(result)
}

fn strength(words: &[String], edition: &Value) -> f64 {
    let sum = words.windows(2).map(|p| edition["transitions"][p[0].as_str()][p[1].as_str()]
        .as_f64().unwrap_or_default()).sum::<f64>();
    sum / words.len().max(1) as f64
}

fn summarize(body: &str, knowledge: &Value, edition: &Value, length: usize) -> Result<String> {
    let mut frequencies = BTreeMap::<String, usize>::new();
    let focus = field(knowledge, "focus").unwrap_or_default().unicode_words()
        .map(str::to_lowercase).collect::<BTreeSet<_>>();
    let mut sentences = Vec::new();
    for line in body.unicode_sentences() {
        let words = line.unicode_words().map(str::to_lowercase).collect::<Vec<_>>();
        if words.is_empty() { continue; }
        let transitions = strength(&words, edition);
        let terms = words.iter().filter(|s| s.chars().count() > 2 || focus.contains(*s))
            .cloned().collect::<BTreeSet<_>>();
        for term in &terms { *frequencies.entry(term.clone()).or_default() += 1; }
        sentences.push((line.trim(), words.len(), terms, transitions));
    }
    if sentences.is_empty() { return Err("E07 found no source sentences.".into()); }
    let count = knowledge["sentences"].as_u64().map(usize::try_from).transpose()?
        .unwrap_or_else(|| sentences.len().div_ceil(3));
    if count == 0 { return Err("E07 summary needs a positive sentence count.".into()); }
    let mut ranked = Vec::new();
    let mut distinct = BTreeSet::new();
    for (i, (line, words, terms, language)) in sentences.iter().enumerate() {
        if !distinct.insert(*line) { continue; }
        let repetition = terms.iter().map(|t| (frequencies[t] as f64).ln_1p()
            + if focus.contains(t) { 4.0 } else { 0.0 }).sum::<f64>();
        let score = repetition / (*words as f64).sqrt() + language +
            1.0 / (1.0 + words.abs_diff(length) as f64 / length as f64);
        ranked.push((i, score));
    }
    ranked.sort_by(|a, b| b.1.total_cmp(&a.1).then(a.0.cmp(&b.0)));
    ranked.truncate(count);
    ranked.sort_by_key(|a| a.0);
    Ok(ranked.into_iter().map(|(i, _)| sentences[i].0).collect::<Vec<_>>().join(" "))
}

fn flow(text: &str, target: usize, sentence_words: usize) -> String {
    let mut result = String::new();
    for paragraph in text.split("\n\n") {
        if !result.is_empty() { result.push_str("\n\n"); }
        let paragraph = paragraph.trim();
        if paragraph.contains('\n') || paragraph.starts_with(['#', '>', '-', '*', '`']) {
            result.push_str(paragraph);
            continue;
        }
        let mut count = 0usize;
        for sentence in paragraph.unicode_sentences() {
            let words = sentence.unicode_words().count();
            if count > 0 && count + words > target && count >= target.saturating_sub(sentence_words) {
                result.push_str("\n\n");
                count = 0;
            } else if count > 0 { result.push(' '); }
            result.push_str(sentence.trim());
            count += words;
        }
    }
    result
}

fn continuation(seed: &str, edition: &Value, count: usize) -> Result<String> {
    let mut last = seed.unicode_words().last().ok_or("E07 needs a starting passage.")?.to_lowercase();
    let mut used = BTreeSet::new();
    let mut words = Vec::new();
    for _ in 0..count {
        let Some(row) = edition["transitions"][last.as_str()].as_object() else { break; };
        let Some((next, _)) = row.iter().filter_map(|(word, p)| Some((word, p.as_f64()?)))
            .filter(|(word, p)| *p > 0.0 && !used.contains(&(last.clone(), (*word).clone())))
            .max_by(|a, b| a.1.total_cmp(&b.1)) else { break; };
        used.insert((last, next.clone()));
        words.push(next.as_str());
        last = next.clone();
    }
    if words.is_empty() {
        return Err("No supported continuation for that ending. Supply the next events in Knowledge.".into());
    }
    Ok(sentence(&words.join(" ")))
}

pub(super) fn write(knowledge: &Value, sources: &[PathBuf], edition: &Value) -> Result<String> {
    let style = |key: &str, default: f64| knowledge[key].as_f64().or_else(|| edition[key].as_f64()).unwrap_or(default);
    let dialogue = style("dialogue", 0.1);
    let line = (style("sentenceWords", 16.0).round() as usize).max(1);
    let block = (style("paragraphWords", 80.0).round() as usize).max(1);
    let mut parts = Vec::<String>::new();
    for path in sources {
        let raw = fs::read_to_string(path)?;
        if raw.contains('\0') { return Err("E07 requires a text original.".into()); }
        parts.push(raw.trim_start_matches('\u{feff}').to_owned());
    }
    if let Some(text) = field(knowledge, "text").or_else(|| field(knowledge, "body"))
        .or_else(|| field(knowledge, "draft")) { parts.push(text.to_owned()); }
    for key in ["sections", "chapters", "paragraphs", "events", "outline", "lines"] {
        if let Some(rows) = knowledge[key].as_array() {
            let mut section = Vec::new();
            for row in rows {
                let literal = paragraph(row, dialogue)?;
                section.push(if matches!(key, "events" | "outline") { sentence(&literal) } else { literal });
            }
            parts.push(section.join(if matches!(key, "events" | "outline") { " " } else { "\n\n" }));
        }
    }
    let mut body = revise(&parts.join("\n\n"), knowledge, edition)?;
    if body.trim().is_empty() { return Err("Select Knowledge containing writing, source passages or events.".into()); }
    let mode = field(knowledge, "operation").or_else(|| field(knowledge, "mode")).unwrap_or("compose");
    match mode {
        "summary" | "summarize" | "summarise" => body = summarize(&body, knowledge, edition, line)?,
        "continue" | "continuation" => {
            let extra = continuation(&body, edition, line)?;
            body.push_str("\n\n");
            body.push_str(&extra);
        }
        "proofread" => body = body.unicode_sentences().map(sentence).collect::<Vec<_>>().join(" "),
        _ => {}
    }
    if !matches!(mode, "edit" | "preserve") { body = flow(&body, block, line); }
    if let Some(title) = field(knowledge, "title") { body = format!("# {title}\n\n{body}"); }
    Ok(body.trim_end().to_owned() + "\n")
}
