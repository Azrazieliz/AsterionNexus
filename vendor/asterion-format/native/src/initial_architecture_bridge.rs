//! Pure bounded graph construction for the existing authenticated acquisition
//! host. The result still requires normal intake, signatures and native replay.
use super::*;

#[no_mangle]
pub extern "system" fn Java_org_asterion_runtime_InitialAcquisition_recovered0(
    mut env:JNIEnv,_:JClass,request:JByteArray,previous:JByteArray,key:JByteArray,
    root:JByteArray,maximum:jni::sys::jlong,recovered:JByteArray)->jbyteArray{
    let result=catch_unwind(AssertUnwindSafe(||->Result<jbyteArray>{
        let admission=host::begin_learning_admission()?;
        let journal=JournalBudget::jni(&mut env,admission.memory_limit())?;
        if admission.memory_limit()<(16<<20)||
            !(1..=journal.request as i32).contains(&env.get_array_length(&request)?)||
            !(0..=journal.progress as i32).contains(&env.get_array_length(&previous)?)||
            !(1..=journal.progress as i32).contains(&env.get_array_length(&recovered)?)||
            !(1..=4096).contains(&env.get_array_length(&root)?)||env.get_array_length(&key)?!=32{
            return Err("E_LIMIT: recovered acquisition wire".into());
        }
        let signer=Digest(env.convert_byte_array(&key)?.try_into().map_err(|_|"E_TYPE: local signing key digest")?);
        let root:std::path::PathBuf=String::from_utf8(env.convert_byte_array(&root)?)?.into();
        let bytes=advance_recovered(&env.convert_byte_array(&request)?,&env.convert_byte_array(&previous)?,
            signer,admission.memory_limit(),journal,&root,u64::try_from(maximum)?,
            &env.convert_byte_array(&recovered)?,&AtomicBool::new(false))?;
        Ok(env.byte_array_from_slice(&bytes)?.into_raw())
    }));
    match result{
        Ok(Ok(reply))=>reply,
        failure=>{
            let message=match failure{Ok(Err(error))=>error.to_string(),_=>"E_INTERNAL: recovered acquisition interrupted".into()};
            #[cfg(target_os="android")] crate::android::report_diagnostic(&mut env,&message);
            #[cfg(not(target_os="android"))] {let _=env.throw_new("java/io/IOException",message);}
            std::ptr::null_mut()
        }
    }
}

// Pure structural preflight for optional compatible initialization. The
// subsequent signed acquisition still authenticates both complete journals
// and actual numerical bytes; no authority or weights are transferred here.
#[no_mangle]
pub extern "system" fn Java_org_asterion_runtime_InitialAcquisition_textFoundationCompatible0(
    mut env:JNIEnv,_:JClass,donor:JByteArray,target:JByteArray)->jni::sys::jboolean{
    let result=catch_unwind(AssertUnwindSafe(||->Result<()>{
        let admission=host::begin_learning_admission()?;
        let journal=JournalBudget::jni(&mut env,admission.memory_limit())?;
        for value in [&donor,&target]{
            if !(1..=journal.request as i32).contains(&env.get_array_length(value)?){
                return Err("E_LIMIT: text foundation compatibility wire".into());
            }
        }
        let donor=env.convert_byte_array(&donor)?;let target=env.convert_byte_array(&target)?;
        let cancel=AtomicBool::new(false);let mut limits=Limits::default();
        limits.memory_bytes=journal.available(learning_memory(admission.memory_limit()),&[donor.len(),target.len()],0)?;
        let input=(donor.len()as u64).checked_add(target.len()as u64).ok_or("E_LIMIT: text foundation inputs")?;
        limits.read_bytes=input;limits.branches=journal.branches();
        limits.work=limits.work.max(input.checked_mul(4).and_then(|v|v.checked_add(limits.memory_bytes/32))
            .ok_or("E_LIMIT: foundation topology preflight work")?);
        let mut budget=Budget::new(limits,&cancel);
        let donor=parse(&donor,&mut budget)?;let target=parse(&target,&mut budget)?;
        let grant=&target["authority"]["textFoundationTransfer"];
        text_foundation::transfer(&donor,&target,grant,&mut budget)?;
        Ok(())
    }));
    match result{
        Ok(Ok(()))=>jni::sys::JNI_TRUE,
        failure=>{
            let message=match failure{Ok(Err(error))=>error.to_string(),_=>"E_INTERNAL: text foundation compatibility interrupted".into()};
            let _=env.throw_new("java/io/IOException",message);jni::sys::JNI_FALSE
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_org_asterion_runtime_InitialAcquisition_expand0(
    mut env:JNIEnv,_:JClass,proposal:JByteArray,plan:JByteArray)->jbyteArray{
    let result=catch_unwind(AssertUnwindSafe(||->Result<jbyteArray>{
        let admission=host::begin_learning_admission()?;
        let journal=JournalBudget::jni(&mut env,admission.memory_limit())?;
        for value in [&proposal,&plan]{
            if !(1..=journal.request as i32).contains(&env.get_array_length(value)?){return Err("E_LIMIT: architecture construction input".into());}
        }
        let proposal=env.convert_byte_array(&proposal)?;let plan=env.convert_byte_array(&plan)?;
        let cancel=AtomicBool::new(false);
        let mut limits=Limits::default();
        limits.memory_bytes=journal.available(learning_memory(admission.memory_limit()),
            &[proposal.len(),plan.len()], 0)?;
        // This pure constructor has no signed learning-work grant. Budget
        // both wire passes, strict shape inspection, the existing graph
        // digest and output, plus the resident topology's measured charge.
        // Never reuse this allowance for a learning or qualification step.
        let input=u64::try_from(proposal.len())?.checked_add(u64::try_from(plan.len())?)
            .ok_or("E_LIMIT: architecture input size")?;
        limits.read_bytes=input;
        limits.output_bytes=journal.request as u64;
        limits.branches=journal.branches();
        let construction=input.checked_add(limits.output_bytes).and_then(|n|n.checked_mul(4))
            .and_then(|n|n.checked_add(limits.memory_bytes/32))
            .ok_or("E_LIMIT: architecture metadata work")?;
        limits.work=limits.work.max(construction);
        let mut budget=Budget::new(limits,&cancel);
        let proposal=parse(&proposal,&mut budget)?;let plan=parse(&plan,&mut budget)?;
        let built=construct_architecture(&proposal,&plan,&mut budget)?;
        let size=host::count_json(&built,journal.request as u64,&cancel)?;
        budget.charge(size as u64,0)?;
        let bytes=host::encode_json(&built,size,&cancel)?;
        Ok(env.byte_array_from_slice(&bytes)?.into_raw())
    }));
    match result{
        Ok(Ok(reply))=>reply,
        failure=>{
            let message=match failure{Ok(Err(error))=>error.to_string(),_=>"E_INTERNAL: architecture construction interrupted".into()};
            let _=env.throw_new("java/io/IOException",message);std::ptr::null_mut()
        }
    }
}
