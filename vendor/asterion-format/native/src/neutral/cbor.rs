//! Deterministic CBOR (RFC 8949 §4.2.1), bounded before allocation.
//!
//! Map keys use bytewise lexical order of deterministic encodings. Indefinite
//! lengths, duplicate keys, non-shortest numbers, non-NFC text and trailing
//! data are rejected. Float values retain signed zero; NaNs have one canonical
//! quiet representation. A declared native type may impose stricter rules.
use crate::Result;
use unicode_normalization::UnicodeNormalization;

#[derive(Clone, Debug, Eq, PartialEq)]
pub enum Value {
    Unsigned(u64),
    /// The represented integer is -1 minus this unsigned argument.
    Negative(u64),
    Bytes(Vec<u8>),
    Text(String),
    Array(Vec<Value>),
    Map(Vec<(Value, Value)>),
    Tag(u64, Box<Value>),
    Bool(bool),
    Null,
    /// IEEE-754 binary64 bits, with a single canonical NaN bit pattern.
    Float(u64),
}

#[derive(Clone, Copy, Debug)]
pub struct Limits {
    pub bytes: usize,
    pub items: usize,
    pub depth: usize,
}
impl Default for Limits {
    fn default() -> Self { Self { bytes: 32 << 20, items: 1_000_000, depth: 128 } }
}

impl Value {
    pub fn text(text: impl AsRef<str>) -> Self {
        Self::Text(text.as_ref().nfc().collect())
    }
    pub fn integer(value: i64) -> Self {
        if value >= 0 { Self::Unsigned(value as u64) }
        else { Self::Negative(value.unsigned_abs() - 1) }
    }
    pub fn float(value: f64) -> Self {
        Self::Float(if value.is_nan() { 0x7ff8_0000_0000_0000 } else { value.to_bits() })
    }
    pub fn map(fields: impl IntoIterator<Item = (u64, Value)>) -> Self {
        Self::Map(fields.into_iter().map(|(k, v)| (Self::Unsigned(k), v)).collect())
    }
    pub fn field(&self, number: u64) -> Result<&Value> {
        if let Self::Map(fields) = self {
            fields.iter().find(|(k, _)| *k == Self::Unsigned(number)).map(|(_, v)| v)
                .ok_or_else(|| format!("E_CBOR: missing field {number}").into())
        } else { Err("E_CBOR: record expected".into()) }
    }
    pub fn exact_fields(&self, keys: &[u64]) -> Result<()> {
        let Self::Map(fields) = self else { return Err("E_CBOR: record expected".into()); };
        if fields.len() != keys.len() || keys.iter().any(|k| self.field(*k).is_err()) {
            return Err("E_CBOR: record fields".into());
        }
        Ok(())
    }
    pub fn unsigned(&self) -> Result<u64> {
        if let Self::Unsigned(n) = self { Ok(*n) } else { Err("E_CBOR: unsigned integer expected".into()) }
    }
    pub fn signed(&self) -> Result<i64> {
        match self {
            Self::Unsigned(n) => Ok(i64::try_from(*n)?),
            Self::Negative(n) if *n <= i64::MAX as u64 => Ok(-1 - *n as i64),
            _ => Err("E_CBOR: signed integer range".into()),
        }
    }
    pub fn bytes(&self) -> Result<&[u8]> {
        if let Self::Bytes(b) = self { Ok(b) } else { Err("E_CBOR: bytes expected".into()) }
    }
    pub fn string(&self) -> Result<&str> {
        if let Self::Text(s) = self { Ok(s) } else { Err("E_CBOR: text expected".into()) }
    }
    pub fn array(&self) -> Result<&[Value]> {
        if let Self::Array(a) = self { Ok(a) } else { Err("E_CBOR: array expected".into()) }
    }
    /// Host JSON projection. Tags/binary/nonfinite numbers have explicit typed
    /// wrappers and cannot be confused with ordinary authored JSON objects.
    pub fn from_json(value: &serde_json::Value) -> Result<Self> {
        Ok(match value {
            serde_json::Value::Null => Self::Null,
            serde_json::Value::Bool(b) => Self::Bool(*b),
            serde_json::Value::Number(n) => {
                if let Some(n) = n.as_u64() { Self::Unsigned(n) }
                else if let Some(n) = n.as_i64() { Self::integer(n) }
                else { Self::float(n.as_f64().filter(|n| n.is_finite()).ok_or("E_CBOR: JSON number")?) }
            },
            serde_json::Value::String(s) => {
                if !s.nfc().eq(s.chars()) { return Err("E_CBOR: JSON text requires explicit NFC normalization".into()); }
                Self::Text(s.clone())
            },
            serde_json::Value::Array(a) => Self::Array(a.iter().map(Self::from_json).collect::<Result<_>>()?),
            serde_json::Value::Object(o) => Self::Map(o.iter().map(|(k, v)| {
                if !k.nfc().eq(k.chars()) { return Err("E_CBOR: JSON key requires explicit NFC normalization".into()); }
                Ok((Self::Text(k.clone()), Self::from_json(v)?))
            }).collect::<Result<_>>()?),
        })
    }
    /// Lossless for the JSON-compatible subset. Callers must explicitly decide
    /// how to display native tags and bytes instead of silently flattening them.
    pub fn to_json(&self) -> Result<serde_json::Value> {
        use serde_json::{Map, Number, Value as J};
        Ok(match self {
            Self::Null => J::Null,
            Self::Bool(b) => J::Bool(*b),
            Self::Unsigned(n) => J::Number(Number::from(*n)),
            Self::Negative(_) => J::Number(Number::from(self.signed()?)),
            Self::Float(bits) => J::Number(Number::from_f64(f64::from_bits(*bits)).ok_or("E_CBOR: nonfinite JSON projection")?),
            Self::Text(s) => J::String(s.clone()),
            Self::Array(a) => J::Array(a.iter().map(Self::to_json).collect::<Result<_>>()?),
            Self::Map(fields) => {
                let mut out = Map::new();
                for (key, value) in fields {
                    if out.insert(key.string()?.to_owned(), value.to_json()?).is_some() {
                        return Err("E_CBOR: duplicate JSON projection key".into());
                    }
                }
                J::Object(out)
            },
            _ => return Err("E_CBOR: native value has no lossless JSON representation".into()),
        })
    }
}

fn half_value(bits: u16) -> f64 {
    let sign = if bits & 0x8000 == 0 { 1.0 } else { -1.0 };
    let exp = (bits >> 10) & 31;
    let frac = bits & 1023;
    match (exp, frac) {
        (0, 0) => if sign > 0.0 { 0.0 } else { -0.0 },
        (0, _) => sign * f64::from(frac) * 2f64.powi(-24),
        (31, 0) => sign * f64::INFINITY,
        (31, _) => f64::NAN,
        _ => sign * (1.0 + f64::from(frac) / 1024.0) * 2f64.powi(i32::from(exp) - 15),
    }
}

fn exact_half(value: f64) -> Option<u16> {
    if value.is_nan() { return Some(0x7e00); }
    let bits = (value as f32).to_bits();
    if (value as f32) as f64 != value && !value.is_infinite() { return None; }
    let sign = ((bits >> 16) & 0x8000) as u16;
    let exponent = ((bits >> 23) & 255) as i32 - 127;
    let fraction = bits & 0x7fffff;
    if value.is_infinite() { return Some(sign | 0x7c00); }
    if value == 0.0 { return Some(sign); }
    let half = if (-14..=15).contains(&exponent) {
        if fraction & 0x1fff != 0 { return None; }
        sign | (((exponent + 15) as u16) << 10) | ((fraction >> 13) as u16)
    } else if (-24..=-15).contains(&exponent) {
        let shift = (-exponent - 1) as u32;
        let full = fraction | 0x800000;
        if full & ((1u32 << shift) - 1) != 0 { return None; }
        sign | ((full >> shift) as u16)
    } else { return None; };
    (half_value(half).to_bits() == value.to_bits()).then_some(half)
}

struct Encoder { bytes: Vec<u8>, remaining: usize, limits: Limits }
impl Encoder {
    fn append(&mut self, data: &[u8]) -> Result<()> {
        if self.bytes.len().checked_add(data.len()).is_none_or(|n| n > self.limits.bytes) {
            return Err("E_LIMIT: CBOR encoded bytes".into());
        }
        self.bytes.try_reserve(data.len())?;
        self.bytes.extend_from_slice(data);
        Ok(())
    }
    fn head(&mut self, major: u8, value: u64) -> Result<()> {
        let prefix = major << 5;
        if value < 24 { self.append(&[prefix | value as u8]) }
        else if value <= 255 { self.append(&[prefix | 24, value as u8]) }
        else if value <= 65535 { self.append(&[prefix | 25])?; self.append(&(value as u16).to_be_bytes()) }
        else if value <= u32::MAX as u64 { self.append(&[prefix | 26])?; self.append(&(value as u32).to_be_bytes()) }
        else { self.append(&[prefix | 27])?; self.append(&value.to_be_bytes()) }
    }
    fn value(&mut self, value: &Value, depth: usize) -> Result<()> {
        if depth > self.limits.depth { return Err("E_LIMIT: CBOR depth".into()); }
        self.remaining = self.remaining.checked_sub(1).ok_or("E_LIMIT: CBOR item count")?;
        match value {
            Value::Unsigned(n) => self.head(0, *n),
            Value::Negative(n) => self.head(1, *n),
            Value::Bytes(b) => { self.head(2, b.len() as u64)?; self.append(b) },
            Value::Text(s) => {
                if !s.nfc().eq(s.chars()) { return Err("E_CBOR: non-NFC text".into()); }
                self.head(3, s.len() as u64)?; self.append(s.as_bytes())
            },
            Value::Array(values) => {
                if values.len() > self.remaining { return Err("E_LIMIT: CBOR array extent".into()); }
                self.head(4, values.len() as u64)?;
                for value in values { self.value(value, depth + 1)?; }
                Ok(())
            },
            Value::Map(fields) => {
                if fields.len().checked_mul(2).is_none_or(|n| n > self.remaining) { return Err("E_LIMIT: CBOR map extent".into()); }
                // Encoded keys are bounded cumulatively; a giant nested key
                // cannot allocate outside the enclosing value's byte grant.
                let mut ordered = Vec::new();
                ordered.try_reserve_exact(fields.len())?;
                let mut key_bytes = 0usize;
                let mut key_items = 0usize;
                for (key, value) in fields {
                    let mut encoder = Encoder { bytes: Vec::new(), remaining: self.remaining - key_items,
                        limits: Limits { bytes: self.limits.bytes.saturating_sub(self.bytes.len() + key_bytes),
                            items: self.remaining - key_items, depth: self.limits.depth } };
                    encoder.value(key, depth + 1)?;
                    key_items += self.remaining - key_items - encoder.remaining;
                    key_bytes = key_bytes.checked_add(encoder.bytes.len()).ok_or("E_LIMIT: CBOR map key bytes")?;
                    ordered.push((encoder.bytes, value));
                }
                self.remaining = self.remaining.checked_sub(key_items).ok_or("E_LIMIT: CBOR keys")?;
                ordered.sort_by(|a, b| a.0.cmp(&b.0));
                if ordered.windows(2).any(|p| p[0].0 == p[1].0) { return Err("E_CBOR: duplicate map key".into()); }
                self.head(5, fields.len() as u64)?;
                for (key, value) in ordered { self.append(&key)?; self.value(value, depth + 1)?; }
                Ok(())
            },
            Value::Tag(tag, value) => { self.head(6, *tag)?; self.value(value, depth + 1) },
            Value::Bool(value) => self.append(&[if *value { 0xf5 } else { 0xf4 }]),
            Value::Null => self.append(&[0xf6]),
            Value::Float(bits) => {
                let value = f64::from_bits(*bits);
                if value.is_nan() && *bits != 0x7ff8_0000_0000_0000 { return Err("E_CBOR: noncanonical NaN value".into()); }
                if let Some(half) = exact_half(value) {
                    self.append(&[0xf9])?; self.append(&half.to_be_bytes())
                } else if (value as f32) as f64 == value {
                    self.append(&[0xfa])?; self.append(&(value as f32).to_bits().to_be_bytes())
                } else { self.append(&[0xfb])?; self.append(&bits.to_be_bytes()) }
            },
        }
    }
}

pub fn encode(value: &Value, limits: Limits) -> Result<Vec<u8>> {
    let mut encoder = Encoder { bytes: Vec::new(), remaining: limits.items, limits };
    encoder.value(value, 0)?;
    Ok(encoder.bytes)
}

struct Decoder<'a> { bytes: &'a [u8], at: usize, remaining: usize, limits: Limits,heap_remaining:usize }
impl<'a> Decoder<'a> {
    fn reserve(&mut self,bytes:usize)->Result<()>{self.heap_remaining=self.heap_remaining.checked_sub(bytes).ok_or("E_LIMIT: CBOR decoded live memory")?;Ok(())}
    fn take(&mut self, length: usize) -> Result<&'a [u8]> {
        let end = self.at.checked_add(length).filter(|n| *n <= self.bytes.len()).ok_or("E_CBOR: truncated value")?;
        let bytes = &self.bytes[self.at..end]; self.at = end; Ok(bytes)
    }
    fn argument(&mut self, additional: u8) -> Result<u64> {
        let value = match additional {
            0..=23 => return Ok(u64::from(additional)),
            24 => u64::from(self.take(1)?[0]),
            25 => u64::from(u16::from_be_bytes(self.take(2)?.try_into()?)),
            26 => u64::from(u32::from_be_bytes(self.take(4)?.try_into()?)),
            27 => u64::from_be_bytes(self.take(8)?.try_into()?),
            _ => return Err("E_CBOR: indefinite or reserved length".into()),
        };
        if value < 24 || (additional > 24 && value <= 255) ||
            (additional > 25 && value <= 65535) || (additional > 26 && value <= u32::MAX as u64) {
            return Err("E_CBOR: non-shortest argument".into());
        }
        Ok(value)
    }
    fn value(&mut self, depth: usize) -> Result<Value> {
        if depth > self.limits.depth { return Err("E_LIMIT: CBOR depth".into()); }
        self.remaining = self.remaining.checked_sub(1).ok_or("E_LIMIT: CBOR item count")?;
        let first = self.take(1)?[0];
        let major = first >> 5; let additional = first & 31;
        if major == 7 {
            return Ok(match additional {
                20 => Value::Bool(false), 21 => Value::Bool(true), 22 => Value::Null,
                25 => {
                    let bits = u16::from_be_bytes(self.take(2)?.try_into()?);
                    let value = half_value(bits);
                    if value.is_nan() && bits != 0x7e00 { return Err("E_CBOR: noncanonical NaN".into()); }
                    Value::float(value)
                },
                26 => {
                    let value = f32::from_bits(u32::from_be_bytes(self.take(4)?.try_into()?)) as f64;
                    if exact_half(value).is_some() { return Err("E_CBOR: non-shortest float".into()); }
                    Value::float(value)
                },
                27 => {
                    let value = f64::from_bits(u64::from_be_bytes(self.take(8)?.try_into()?));
                    if value.is_nan() || (value as f32) as f64 == value { return Err("E_CBOR: non-shortest float".into()); }
                    Value::float(value)
                },
                _ => return Err("E_CBOR: unsupported simple value".into()),
            });
        }
        let argument = self.argument(additional)?;
        Ok(match major {
            0 => Value::Unsigned(argument), 1 => Value::Negative(argument),
            2 | 3 => {
                let length = usize::try_from(argument)?;
                if length > self.limits.bytes { return Err("E_LIMIT: CBOR byte string".into()); }
                self.reserve(length)?;
                let raw = self.take(length)?;
                if major == 2 {let mut bytes=Vec::new();bytes.try_reserve_exact(length)?;bytes.extend_from_slice(raw);Value::Bytes(bytes)}
                else {
                    let text = std::str::from_utf8(raw)?;
                    // Canonical composition can temporarily buffer a long
                    // combining sequence. Reserve that bounded iterator state
                    // before inspecting it, then release the transient share.
                    let scratch=if text.is_ascii(){0}else{length.checked_mul(8).ok_or("E_LIMIT: NFC iterator memory")?};self.reserve(scratch)?;
                    if !text.nfc().eq(text.chars()) { return Err("E_CBOR: non-NFC text".into()); }
                    self.heap_remaining+=scratch;let mut owned=String::new();owned.try_reserve_exact(length)?;owned.push_str(text);Value::Text(owned)
                }
            },
            4 => {
                let length = usize::try_from(argument)?;
                if length > self.remaining || length > self.bytes.len() - self.at { return Err("E_LIMIT: CBOR array count".into()); }
                self.reserve(length.checked_mul(std::mem::size_of::<Value>()).ok_or("E_LIMIT: CBOR array storage")?)?;
                let mut values = Vec::new(); values.try_reserve_exact(length)?;
                for _ in 0..length { values.push(self.value(depth + 1)?); }
                Value::Array(values)
            },
            5 => {
                let length = usize::try_from(argument)?;
                if length.checked_mul(2).is_none_or(|n| n > self.remaining || n > self.bytes.len() - self.at) {
                    return Err("E_LIMIT: CBOR map count".into());
                }
                self.reserve(length.checked_mul(std::mem::size_of::<(Value,Value)>()).ok_or("E_LIMIT: CBOR map storage")?)?;
                let mut values = Vec::new(); values.try_reserve_exact(length)?;
                let mut previous: Option<&[u8]> = None;
                for _ in 0..length {
                    let start = self.at;
                    let key = self.value(depth + 1)?;
                    let encoded_key = &self.bytes[start..self.at];
                    if previous.is_some_and(|p| p >= encoded_key) { return Err("E_CBOR: duplicate or unordered map key".into()); }
                    previous = Some(encoded_key);
                    let value = self.value(depth + 1)?;
                    values.push((key, value));
                }
                Value::Map(values)
            },
            6 => {self.reserve(std::mem::size_of::<Value>())?;Value::Tag(argument, Box::new(self.value(depth + 1)?))},
            _ => return Err("E_CBOR: invalid major type".into()),
        })
    }
}

pub fn decode(bytes: &[u8], limits: Limits) -> Result<Value> {
    let heap=limits.bytes.checked_mul(9).and_then(|n|n.checked_add(limits.items.checked_mul(std::mem::size_of::<Value>())?)).and_then(|n|n.checked_add(std::mem::size_of::<Value>())).ok_or("E_LIMIT: CBOR default decoded extent")?;
    decode_bounded(bytes,limits,heap)
}
/// Bound the owned decoded tree before each allocation. Input bytes already
/// belong to the caller and must be charged separately when both remain live.
pub fn decode_bounded(bytes:&[u8],limits:Limits,heap:usize)->Result<Value>{
    if bytes.len() > limits.bytes { return Err("E_LIMIT: CBOR input bytes".into()); }
    let mut decoder = Decoder { bytes, at: 0, remaining: limits.items, limits,heap_remaining:heap };
    decoder.reserve(std::mem::size_of::<Value>())?;
    let value = decoder.value(0)?;
    if decoder.at != bytes.len() { return Err("E_CBOR: trailing data".into()); }
    Ok(value)
}

/// Retained native tree size, including capacities and boxed tag values. This
/// lets a host share one grant with a subsequent lossless display projection.
pub fn value_bytes(value:&Value,limit:u64)->Result<u64>{
    fn walk(value:&Value,limit:u64,depth:usize)->Result<u64>{
        if depth>128{return Err("E_LIMIT: CBOR retained value depth".into());}
        let unit=std::mem::size_of::<Value>()as u64;let mut total=unit;
        let add=|total:&mut u64,bytes:u64|->Result<()>{*total=total.checked_add(bytes).filter(|n|*n<=limit).ok_or("E_LIMIT: CBOR retained value memory")?;Ok(())};
        match value{
            Value::Bytes(bytes)=>add(&mut total,bytes.capacity()as u64)?,Value::Text(text)=>add(&mut total,text.capacity()as u64)?,
            Value::Array(values)=>{add(&mut total,(values.capacity()as u64).checked_mul(unit).ok_or("E_LIMIT: CBOR array capacity")?)?;for value in values{add(&mut total,walk(value,limit,depth+1)?.saturating_sub(unit))?;}},
            Value::Map(values)=>{add(&mut total,(values.capacity()as u64).checked_mul(2*unit).ok_or("E_LIMIT: CBOR map capacity")?)?;for(key,value)in values{add(&mut total,walk(key,limit,depth+1)?.saturating_sub(unit))?;add(&mut total,walk(value,limit,depth+1)?.saturating_sub(unit))?;}},
            Value::Tag(_,value)=>add(&mut total,walk(value,limit,depth+1)?)?,_=>{},
        }
        if total>limit{return Err("E_LIMIT: CBOR retained value memory".into());}Ok(total)
    }walk(value,limit,0)
}
