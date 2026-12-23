//! The native learning-cycle Work ABI admits at most 64 MiB of control state.
//! This is an outer representation limit, not a reservation. The Java heap
//! and the actual native lease must both admit the exact journal separately.
//! Tensor/sample bytes never become inline JSON to exploit a larger envelope.
use super::{learning_memory, JNIEnv, Result, PROGRESS, REQUEST};

#[derive(Clone, Copy)]
pub(super) struct JournalBudget {
    pub request: usize,
    pub progress: usize,
}
impl JournalBudget {
    pub const LEGACY: Self = Self { request: REQUEST, progress: PROGRESS };
    pub fn from_memory(bytes: u64) -> Self {
        // At most two requests, two input receipts and one output can cross
        // a paired/refined boundary together. Leave headroom for signatures,
        // heap objects, JNI copies and independently metered native parsing.
        let progress = (bytes / 32).clamp(PROGRESS as u64, 64 << 20) as usize;
        Self { request: progress / 2, progress }
    }
    /// Plans and progress are different records. Preserve every previously
    /// admissible 6 MiB plan; larger projections share the admitted journal
    /// window, less room for host-only fields in the 64 MiB construction ABI.
    /// This does not determine the tensor layout or change any signed bytes.
    pub fn plan(self) -> usize {
        self.progress.clamp(6 << 20, (64 - 2) << 20)
    }
    /// An output byte[] must fit the managed heap *now*, even if its maximum
    /// was sufficient when the native proof walk began. Leave room for the
    /// strict UTF-8 pass and structural admission by the receiving host.
    pub fn admit_reply(env:&mut JNIEnv, bytes:usize) -> Result<()> {
        let vm=env.call_static_method("java/lang/Runtime","getRuntime","()Ljava/lang/Runtime;",&[])?.l()?;
        let max=u64::try_from(env.call_method(&vm,"maxMemory","()J",&[])?.j()?)?;
        let total=u64::try_from(env.call_method(&vm,"totalMemory","()J",&[])?.j()?)?;
        let free=u64::try_from(env.call_method(&vm,"freeMemory","()J",&[])?.j()?)?;
        let left=total.checked_sub(free).and_then(|used|max.checked_sub(used));
        if left.is_none_or(|room|bytes as u64>room/4){
            return Err("E_RESOURCE_EXHAUSTED: managed lowering response workspace".into());
        }
        Ok(())
    }
    /// One digest slot costs at least 64 UTF-8 bytes. Permit the index and
    /// verification passes over an admitted receipt; tiny graphs retain the
    /// standard branch ceiling. Every branch still spends independent work.
    /// This is used only when creating a standalone acquisition budget, never
    /// to widen an existing task, signed opening or child session.
    pub fn branches(self) -> u64 {
        super::Limits::default().branches.max(2 * (self.progress as u64 / 64))
    }
    pub fn jni(env: &mut JNIEnv, lease: u64) -> Result<Self> {
        let vm = env.call_static_method("java/lang/Runtime", "getRuntime",
            "()Ljava/lang/Runtime;", &[])?.l()?;
        let heap = u64::try_from(env.call_method(&vm, "maxMemory", "()J", &[])?.j()?)?;
        if heap == 0 { return Err("E_RESOURCE_EXHAUSTED: unavailable managed heap".into()) }
        Ok(Self::from_memory(learning_memory(lease).min(heap)))
    }
    /// Reserve raw inputs and the largest permitted output while decoded
    /// graphs are live. Callers independently account their fixed control
    /// space (paths, proof material, registry, witness and plan). All array
    /// lengths are checked before copying across JNI.
    pub fn available(self, resident: u64, sizes: &[usize], floor: u64) -> Result<u64> {
        let mut wire = self.progress as u64;
        for size in sizes {
            wire = wire.checked_add(u64::try_from(*size)?).ok_or("E_LIMIT: journal wire sum")?;
        }
        let cost = wire.checked_mul(2).and_then(|n|n.checked_add(64 << 10))
            .ok_or("E_LIMIT: journal transfer workspace")?;
        resident.checked_sub(floor.max(cost)).filter(|n| *n >= 65536)
            .ok_or_else(||"E_RESOURCE_EXHAUSTED: authenticated journal transfer workspace".into())
    }
}

#[cfg(test)]
mod plan_tests {
    use super::JournalBudget;
    #[test]
    fn lowering_layout_does_not_set_the_wire_grant(){
        assert_eq!(JournalBudget::LEGACY.plan(),6<<20);
        assert_eq!(JournalBudget::from_memory(96<<20).plan(),6<<20);
        assert_eq!(JournalBudget::from_memory(512<<20).plan(),16<<20);
        assert_eq!(JournalBudget::from_memory(u64::MAX).plan(),62<<20);
    }
}
