//! Conservative relation acquisition from ordinary captions. A recognized
//! sentence is evidence about that scene, not a command, identity match,
//! physical certification or a canonical obligation.
pub(super) type Relation = (String, String, String);

pub(super) fn caption(text: &str) -> Option<(Relation, bool)> {
    let text = text.trim().trim_end_matches('.').trim();
    // Do not turn questions, imperatives, quotations, multi-clause sentences
    // or markup into a single asserted relation.
    if text.len() > 200 || text.bytes().any(|b| !(b.is_ascii_alphanumeric() || matches!(b,b' '|b'\t'|b'-'|b'_'))) {
        return None;
    }
    let lower = text.to_ascii_lowercase();
    let mut tokens = lower.split_ascii_whitespace();
    fn label<'a>(tokens: &mut impl Iterator<Item=&'a str>) -> Option<&'a str> {
        let first = tokens.next()?;
        let word = if matches!(first,"the"|"a"|"an"){tokens.next()?} else {first};
        if word.len() > 32 || !word.as_bytes().first().is_some_and(u8::is_ascii_alphabetic)
            || matches!(word,"if"|"not"|"never"|"this"|"that"|"they"|"it"|"there"|"someone"|"something") {
            return None;
        }
        Some(word)
    }
    let mut a = label(&mut tokens)?;
    let link = tokens.next()?;
    let mut negate = false;
    let (relationship, reverse) = match link {
        "touches" => ("touch", false),
        "does" if tokens.next()?=="not" && tokens.next()?=="touch" => {negate=true;("touch", false)},
        "is" | "are" | "sits" | "stands" | "lies" | "rests" => {
            let first = tokens.next()?;
            negate = first=="not";
            let spatial=if negate {tokens.next()?} else {first};
            match spatial {
                "above" => ("above",false),
                "below" => ("above",true),
                "inside" | "within" => ("inside",false),
                "left" if tokens.next()?=="of" => ("left",false),
                "right" if tokens.next()?=="of" => ("left",true),
                "larger" if tokens.next()?=="than" => ("larger",false),
                "smaller" if tokens.next()?=="than" => ("larger",true),
                _ => return None,
            }
        },
        _ => return None,
    };
    let mut z=label(&mut tokens)?;
    if a==z || tokens.next().is_some(){return None;}
    if reverse || relationship=="touch" && a>z {std::mem::swap(&mut a,&mut z);}
    Some(((a.to_owned(),relationship.to_owned(),z.to_owned()),negate))
}
