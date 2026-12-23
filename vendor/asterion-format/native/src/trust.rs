//! Offline trust contracts. Keys belong to the authorized host, never to executable
//! package expressions. A publisher label is not a trusted identity unless the host
//! independently pins the public key. Encryption does not erase immutable history.
use crate::{canonical,executor::Environment,persistence::{hash,ident},session::{string,Session},Result};
use chacha20poly1305::{aead::{Aead,KeyInit,Payload},XChaCha20Poly1305,XNonce};
use ed25519_dalek::{Signature,Signer,SigningKey,VerifyingKey};
use serde_json::{json,Value};
use std::sync::atomic::{AtomicBool,Ordering};

const MAX_PLAINTEXT:usize=512*1024;
fn cancel(c:&AtomicBool)->Result<()>{
    if c.load(Ordering::Relaxed){Err("E_CANCELLED".into())}else{Ok(())}
}
fn hex(bytes:&[u8])->String {
    const HEX:&[u8;16]=b"0123456789abcdef";
    let mut out=String::with_capacity(bytes.len()*2);
    for b in bytes {out.push(HEX[(b>>4)as usize]as char);out.push(HEX[(b&15)as usize]as char);}
    out
}
fn decode(s:&str,limit:usize)->Result<Vec<u8>> {
    if s.len()%2!=0||s.len()/2>limit{return Err("E_LIMIT: hex extent".into());}
    fn digit(b:u8)->Result<u8>{
        match b{b'0'..=b'9'=>Ok(b-b'0'),b'a'..=b'f'=>Ok(b-b'a'+10),_=>Err("E_TYPE: lowercase hex".into())}
    }
    s.as_bytes().chunks_exact(2).map(|p|Ok(digit(p[0])?*16+digit(p[1])?)).collect()
}
fn fixed<const N:usize>(s:&str)->Result<[u8;N]>{
    decode(s,N)?.try_into().map_err(|_|"E_TYPE: key or signature length".into())
}
fn key(q:&Value)->Result<[u8;32]>{fixed(string(q,"key")?)}
fn random<const N:usize>()->Result<[u8;N]>{
    let mut bytes=[0u8;N];getrandom::fill(&mut bytes).map_err(|e|format!("E_RANDOM: {e}"))?;Ok(bytes)
}
fn scope(s:&Session,q:&Value)->Result<Value>{
    let id=string(q,"id")?;let ty=string(q,"type")?;
    if !ident(id)||ty.len()>100{return Err("E_TYPE: encryption scope".into());}
    crate::schema::object(&json!({"id":id,"type":ty,"refs":[],"value":null}))?;
    Ok(json!({"domain":"asterion.sealed-value/1","package":s.manifest["id"],"id":id,"type":ty}))
}
fn signed_message(s:&Session,revision:&str,publisher:&str,public:&str)->Result<Value>{
    if publisher.is_empty()||publisher.len()>256{return Err("E_TYPE: publisher label".into());}
    let manifest=s.package.manifest(revision)?;
    if manifest["version"]!=2||manifest["id"]!=s.manifest["id"]||manifest["profile"]!=s.manifest["profile"]{
        return Err("E_SCOPE: signed revision".into());
    }
    Ok(json!({"domain":"asterion.revision-signature/1","package":manifest["id"],
        "profile":manifest["profile"],"revision":revision,"publisher":publisher,"publicKey":public}))
}
// Verify a deliberately small proof-carrying component profile. The claim is
// reconstructed from the actual pinned operator, not accepted from an unrelated theorem.
fn certified(s:&Session,q:&Value)->Result<Value>{
    let id=string(q,"id")?;
    let o=s.package.object(&s.revision,id)?;
    let v=&o["value"];
    if o["type"]!="core:certificate"||v["profile"]!="integer-sign-output/1"{
        return Err("E_PROOF_OBLIGATION: unsupported certificate".into());
    }
    let target=string(v,"target")?;
    let (owner,k)=target.split_once('/').ok_or("E_SCOPE")?;
    if owner!=s.manifest["id"]{return Err("E_SCOPE: local certified entry".into());}
    let env=s.env()?;
    let operator=env.validate_object(target)?;
    if operator["type"]!="core:operator"||operator.get("schema").is_some()||
        !operator["refs"].as_array().is_some_and(|r|r.is_empty())||
        v["operatorHash"]!=s.manifest["objects"][k]{
        return Err("E_PROOF_OBLIGATION: pinned local pure operator required".into());
    }
    let value=&operator["value"];
    let inputs=value["inputs"].as_object().ok_or("E_TYPE")?;
    if value["output"]!="int"||!inputs.values().all(|t|t=="int")||
        !s.manifest["entrypoints"].as_array().ok_or("E_SCHEMA")?.iter().any(|e|e.as_str()==Some(k)){
        return Err("E_PROOF_OBLIGATION: integer entry signature".into());
    }
    // Only the syntax covered by integer-sign/1 is eligible. No call/read/opaque
    // dependency can be smuggled into a proof that purports to certify execution.
    let proof=json!({"id":"Claim","type":"theory:formula","refs":[],"value":{
        "variables":value["inputs"],"assumptions":[],
        "claim":{"op":"not","args":[{"op":"lt","args":[value["body"],{"op":"lit","value":0}]}]}
    }});
    if v["proof"]!=proof["value"]{return Err("E_PROOF_OBLIGATION: claim is not bound to operator".into());}
    crate::compiler::validate_operator(&operator,&|a|env.resolve(owner,a))?;
    let result=crate::profiles::proof(&proof)?;
    if result["state"]!="proven"{return Err("E_PROOF_OBLIGATION: sign proof not established".into());}
    Ok(json!({"verified":true,"certificate":id,"target":target,"operatorHash":v["operatorHash"],
        "revision":s.revision,"claim":"nonnegative mathematical integer output for successful evaluation",
        "scope":"integer-sign/1 structural theorem; safe-integer overflow is an execution error, not certified totality",
        "proof":result}))
}
pub(crate) fn request(s:&mut Session,q:&Value,c:&AtomicBool)->Result<Value>{
    cancel(c)?;
    match string(q,"method")?{
        "generateKey"=>{
            match string(q,"kind")?{
                "publisher"=>{let key=SigningKey::from_bytes(&random::<32>()?);
                    Ok(json!({"kind":"publisher","privateKey":hex(&key.to_bytes()),"publicKey":hex(&key.verifying_key().to_bytes())}))},
                "encryption"=>Ok(json!({"kind":"encryption","key":hex(&random::<32>()?)})),
                _=>Err("E_TYPE: key kind".into())
            }
        }
        "signRevision"=>{
            let revision=q.get("revision").map_or(Some(s.revision.as_str()),Value::as_str).ok_or("E_TYPE: revision")?;
            let key=SigningKey::from_bytes(&key(q)?);
            let public=hex(&key.verifying_key().to_bytes());
            let message=signed_message(s,revision,string(q,"publisher")?,&public)?;
            // Read/verify the actual package before signing. The signature is detached
            // so that it does not change the snapshot it authenticates.
            s.package.verify(revision,c)?;
            let signature=key.sign(canonical(&message)?.as_bytes());
            Ok(json!({"message":message,"signature":hex(&signature.to_bytes())}))
        }
        "verifySignature"=>{
            let envelope=&q["envelope"];let message=&envelope["message"];
            let public=string(message,"publicKey")?;
            let expected=signed_message(s,string(message,"revision")?,string(message,"publisher")?,public)?;
            if &expected!=message{return Err("E_INTEGRITY: signed message context".into());}
            let key=VerifyingKey::from_bytes(&fixed::<32>(public)?)?;
            let signature=Signature::from_bytes(&fixed::<64>(string(envelope,"signature")?)?);
            key.verify_strict(canonical(message)?.as_bytes(),&signature)?;
            let trusted=if let Some(pin)=q.get("trustedPublicKey"){
                if pin.as_str()!=Some(public){return Err("E_AUTHORITY: untrusted publisher key".into());}true
            }else{false};
            let integrity=s.package.verify(string(message,"revision")?,c)?;
            Ok(json!({"valid":true,"trustedPublisher":trusted,"message":message,"integrity":integrity,
                "note":"Trust requires an independently configured public key."}))
        }
        "sealValue"=>{
            let aad=scope(s,q)?;
            if s.manifest["objects"].get(string(q,"id")?).is_some(){
                return Err("E_AUTHORITY: seal new values only; prior plaintext revisions cannot be erased".into());
            }
            let plaintext=canonical(q.get("value").ok_or("E_TYPE: value")?)?;
            if plaintext.len()>MAX_PLAINTEXT{return Err("E_LIMIT: sealed value".into());}
            let cipher=XChaCha20Poly1305::new((&key(q)?).into());
            let nonce=random::<24>()?;
            let context=canonical(&aad)?;
            let bytes=cipher.encrypt(XNonce::from_slice(&nonce),Payload{msg:plaintext.as_bytes(),aad:context.as_bytes()})
                .map_err(|_|"E_CRYPTO: encryption")?;
            Ok(json!({"object":{"id":aad["id"],"type":"core:sealed","refs":[],"authority":"fixed",
                "value":{"profile":"xchacha20poly1305/1","scope":aad,"nonce":hex(&nonce),"ciphertext":hex(&bytes)}},
                "persisted":false,"warning":"No plaintext is stored by this operation. Keep the key outside the package."}))
        }
        "openSealed"=>{
            let id=string(q,"id")?;
            let object=s.package.object(&s.revision,id)?;
            let v=&object["value"];
            if object["type"]!="core:sealed"||v["profile"]!="xchacha20poly1305/1"{
                return Err("E_TYPE: sealed value".into());
            }
            let expected=scope(s,&json!({"id":id,"type":v["scope"]["type"]}))?;
            if expected!=v["scope"]{return Err("E_INTEGRITY: sealed object scope".into());}
            let cipher=XChaCha20Poly1305::new((&key(q)?).into());
            let nonce=fixed::<24>(string(v,"nonce")?)?;
            let bytes=decode(string(v,"ciphertext")?,MAX_PLAINTEXT+16)?;
            let aad=canonical(&expected)?;
            let decrypted=cipher.decrypt(XNonce::from_slice(&nonce),Payload{msg:&bytes,aad:aad.as_bytes()})
                .map_err(|_|"E_CRYPTO: authentication failed")?;
            let value:Value=serde_json::from_slice(&decrypted)?;
            if canonical(&value)?.as_bytes()!=decrypted.as_slice(){return Err("E_INTEGRITY: sealed canonical value".into());}
            Ok(json!({"id":id,"type":expected["type"],"value":value,"revision":s.revision,"persisted":false}))
        }
        "verifyComponent"=>certified(s,q),
        "certifiedRun"=>{
            let proof=certified(s,q)?;
            let receipt=s.env()?.run_with(string(&proof,"target")?,&q["inputs"],0,false,c)?;
            if receipt["result"].as_i64().is_none_or(|n|n<0){return Err("E_INTEGRITY: proof/evaluation mismatch".into());}
            Ok(json!({"certificate":proof,"execution":receipt}))
        }
        _=>Err("E_CAPABILITY: trust request".into()),
    }
}
