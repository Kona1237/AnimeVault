use jni::{
    objects::{JClass, JIntArray},
    sys::jintArray,
    JNIEnv,
};

// Stable buckets preserve the user's existing sort inside each relevance tier.
fn rank(flags: &[i32]) -> Option<Vec<i32>> {
    let mut tiers: [Vec<i32>; 3] = Default::default();
    for (i, &flag) in flags.iter().enumerate() {
        tiers.get_mut(flag as usize)?.push(i as i32);
    }
    Some(tiers.into_iter().rev().flatten().collect())
}
#[no_mangle]
pub extern "system" fn Java_pl_jankonkol_animevault_ui_DiscoveryNative_hybridOrder(
    mut env: JNIEnv,
    _: JClass,
    flags: JIntArray,
) -> jintArray {
    (|| {
        let n = env.get_array_length(&flags).ok()?;
        let mut values = vec![0; n as usize];
        env.get_int_array_region(&flags, 0, &mut values).ok()?;
        let out = rank(&values)?;
        let result = env.new_int_array(n).ok()?;
        env.set_int_array_region(&result, 0, &out).ok()?;
        Some(result.into_raw())
    })()
    .unwrap_or(std::ptr::null_mut())
}
#[test]
fn stable_exact_prefix_and_fragment() {
    assert_eq!(rank(&[1, 0, 2, 1, 2, 0]), Some(vec![2, 4, 0, 3, 1, 5]));
    assert_eq!(rank(&[-1]), None);
    assert_eq!(rank(&[3]), None);
}
