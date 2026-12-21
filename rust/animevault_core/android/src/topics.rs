use jni::{
    objects::{JClass, JFloatArray, JString},
    sys::jintArray,
    JNIEnv,
};

// Require a topical anchor so that a nearest neighbour cannot force an unrelated tag.
// Prefixes cover inflections. The score is a cosine similarity, not a probability.
const CUES:[&str;5]=[
"sport athlet teammat match tournament league stadium coach goalkeep soccer football volley basket tennis baseball relay marathon sprint swimmer swimming race racing championship medal gymnast boxing judo karate fencing hockey skater cyclist trainer zawodni zawodach zawodów trener boisk turniej drużyn mecz bramkar strzelc piłk koszyk siatk pływa sztafet mistrzostw wyścig bieżni biegacz podium lekkoatlety",
"music band singer song guitar concert album choir vocal melod violin drum piano pianist orchestra trumpet flute saxophon rehearsal symphon composer performanc muzy śpiew piosen kapel gitar koncert chór wokal skrzyp perkus pianin fortep orkiestr trąbk flet saksofon symfon kompozy nagrywa śpiew nuty zespół",
"space planet cosmo orbit astronaut rocket lunar moon galaxy galaxies starship alien interstellar nebula asteroid comet satellite marsian martian telescope kosm planet orbit astron rakiet księży galakt gwiazd asteroid komet satelit międzygwiezd marsja teleskop",
"cook chef kitchen bake baker baking pastry bread recipe restaurant soup dessert culinary meal cake noodles ramen dish ingredient stew broth tasting cuisine restaurac kuch gotow piecz piekar cukierni chleb przepis zup deser kulinar posił potraw smak ciast makaron składnik bulion smaż piekarn",
"detective crime murder clue suspect theft myster investig disappearance evidence culprit stolen witness alibi thief thieves puzzl inspector missing fingerprint detektyw śledzt zagad tajemni zbrodni morder poszlak podejrz kradzież zaginię tropi dowod sprawc skradzion świadk złodziej inspektor zaginion odcisk"
];
fn select(text: &str, scores: &[f32; 5]) -> Vec<i32> {
    if scores.iter().any(|s| !s.is_finite()) {
        return vec![];
    }
    let body = text.to_lowercase();
    let mut ranked = Vec::new();
    for (i, &score) in scores.iter().enumerate() {
        if score < 0.30 {
            continue;
        }
        let cues = CUES[i]
            .split_whitespace()
            .filter(|cue| {
                body.split(|c: char| !c.is_alphabetic())
                    .any(|w| w.starts_with(cue))
            })
            .take(2)
            .count();
        if cues > 0 {
            ranked.push((score + 0.05 * cues as f32, i as i32));
        }
    }
    ranked.sort_by(|a, b| b.0.total_cmp(&a.0));
    ranked.into_iter().take(3).map(|p| p.1).collect()
}
#[no_mangle]
pub extern "system" fn Java_pl_jankonkol_animevault_ui_DiscoveryNative_topics(
    mut env: JNIEnv,
    _: JClass,
    body: JString,
    scores: JFloatArray,
) -> jintArray {
    (|| {
        let text: String = env.get_string(&body).ok()?.into();
        let mut v = [0.; 5];
        if env.get_array_length(&scores).ok()? != 5 {
            return None;
        }
        env.get_float_array_region(&scores, 0, &mut v).ok()?;
        let ids = select(&text, &v);
        let array = env.new_int_array(ids.len() as i32).ok()?;
        env.set_int_array_region(&array, 0, &ids).ok()?;
        Some(array.into_raw())
    })()
    .unwrap_or(std::ptr::null_mut())
}
#[test]
fn abstains_and_limits() {
    assert!(select("a garden", &[0.99; 5]).is_empty());
    assert!(select("kosmos", &[0.29; 5]).is_empty());
    assert_eq!(
        select("mecz chór orbita przepis", &[0.4, 0.8, 0.7, 0.6, 0.5]),
        vec![1, 2, 3]
    );
}
