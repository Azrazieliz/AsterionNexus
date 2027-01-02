#!/usr/bin/env python3
"""Compare APK model and taxonomy bytes to validated build inputs; no placeholders."""
import hashlib
import gzip
import json
import pathlib
import sys
import zipfile
import admit_asterion_runtime as runtime
import prepare_nexus_ovest as ovest

SDK_OUTPUT = pathlib.Path(__file__).resolve().parents[1] / "app/build/asterion-sdk"

ROOT = pathlib.Path(__file__).resolve().parents[1]
FUSION = ROOT / "fusion/src/main/assets"
APP = ROOT / "app/src/main/assets"
RETIRED_VISUAL_ASSETS = {"assets/bundled_wd_vit_v3.zip", "assets/bundled_anime_person_v11_n.onnx"}
TRANSLATION_FILES = ("manifest.json", "encoder.onnx", "decoder.onnx", "source.spm", "target.spm", "vocab.json", "config.json")
TAXONOMY = "nexus_reference_knowledge/owner_taxonomy_20261128"
# Frozen symbolic operators only, checked again by each intake at point
# of use. No evidence, optimizer data or trained first edition may ship here.
WRITING_GRAPH = "assets/asterion/writing-graphs-v1.json"
WRITING_SHA = "120e63bf467416d753f183e6a82e13186396c00f5b4bf358a3bbaa372275cf1d"
SOUND_GRAPH = "assets/asterion/sound-graphs-v1.json"
SOUND_SHA = "ca21b783a8073d94d17256f3f1a7a7eea6720eb0cb02a6003391a6251df1f46c"
IMAGE_GRAPH = "assets/asterion/image-graphs-v1.json"
IMAGE_SHA = "a3e7364a4a1f7c109a01e2c87c0c237f18500ac8f2ce9a73d6092a0bef054667"
RADIOMETRIC_GRAPH = "assets/asterion/radiometric-graphs-v1.json"
RADIOMETRIC_SHA = "6f1744f5e108b375f0040cd7cb73f40a557c74d0c6499bfd16d5230195aedd0a"
GEOMETRY_GRAPH = "assets/asterion/geometry-graphs-v1.json"
GEOMETRY_SHA = "259889a99abf5bfe87221a18ea8534d2172d07717cfef6d942d661d3203b6eda"
ANIMATION_GRAPH = "assets/asterion/animation-graphs-v1.json"
ANIMATION_SHA = "bc86f8019f246a3c2daf622035621b2be0b028718ee415843303e0aac1192295"
RECOGNITION_GRAPH = "assets/asterion/recognition-graphs-v1.json"
RECOGNITION_SHA = "fa93624061a58e29ed275ae53c6e625b30ebd54e3a12031348e92ca11caed3f6"
VOICE_GRAPH = "assets/asterion/voice-graphs-v1.json"
VOICE_SHA = "ee9274bb5dd644d5eb874c305a17cce7a96b5e338f607c44376190bd9be22c66"
VOICE_LIBRARY_GRAPH = "assets/asterion/voice-graphs-library48k-v2.json"
VOICE_LIBRARY_SHA = "c7514afc8a12100cad82e70733c916f3a1eb6582ae174f8172cc6202211ba9fa"
CREATOR_GRAPH = "assets/asterion/creator-graphs-v1.json"
CREATOR_SHA = "517aa099d78380aaa24d63c65fb755a0704d37dc810104224fca23514d832409"
CREATOR_HISTORICAL_WIDE_GRAPH = "assets/asterion/creator-graphs-v2.json"
CREATOR_HISTORICAL_WIDE_SHA = "40f3bd1404daa20df8d9bb7d042db74860ae99b23c88449152cc6455a417b34e"
CREATOR_SEMANTIC_GRAPH = "assets/asterion/creator-graphs-v3.json"
CREATOR_SEMANTIC_SHA = "72abb632fe6ae0ae2956ab834234b562faf12c46aa8ff05c253735285771989c"
CREATOR_DETAIL_GRAPH = "assets/asterion/creator-graphs-v4.json"
CREATOR_DETAIL_SHA = "b9666fad68a34d793017d934b3810b4a8a019bf01dddd03abfb8644d40258624"
NEXUS_GRAPHS = {
    CREATOR_GRAPH: ("Creator legacy", CREATOR_SHA),
    CREATOR_HISTORICAL_WIDE_GRAPH: ("Creator historical wide", CREATOR_HISTORICAL_WIDE_SHA),
    CREATOR_SEMANTIC_GRAPH: ("Creator semantic", CREATOR_SEMANTIC_SHA),
    CREATOR_DETAIL_GRAPH: ("Creator native detail", CREATOR_DETAIL_SHA),
    "assets/asterion/creator-graphs-v5.json": ("Creator large native v5", "5359adef7ddc179b9f1bf33575beac212cd8e9510936e434e47884d27d5530f7"),
    "assets/asterion/creator-graphs-v6.json": ("Creator large native v6", "a6be8c914fd3ae895eb42258900892aaf27e1ac6266bf436872db7473bacb069"),
    "assets/asterion/creator-graphs-v7.json": ("Creator large native v7", "614086e3b17c167240a0bbce5be19bf5dfb7ceb24fcd68cd094a14b665099988"),
    VOICE_GRAPH: ("Voice", VOICE_SHA),
    VOICE_LIBRARY_GRAPH: ("Voice Library 48 kHz", VOICE_LIBRARY_SHA),
    WRITING_GRAPH: ("Writing", WRITING_SHA),
    "assets/asterion/writing-graphs-v2.json": ("Writing writing-graphs v2", "e6374f32227b318366337dda78f0c7968b64704bb0e186344ad0402741d08eb7"),
    "assets/asterion/writing-graphs-v3.json": ("Writing writing-graphs v3", "f20e476a5f086484d82b969d0ed3ceeb2c29e4334833745e3706fcba53e8d512"),
    "assets/asterion/writing-graphs-v4.json": ("Writing writing-graphs v4", "80d2c480fc2090320a3a57bbe1c7cc378974d1c3c16aeff906358a91a4b6d9dd"),
    "assets/asterion/writing-library-graphs-v1.json": ("Writing writing-library-graphs v1", "5df3ab991b71232b100f201f50dd6e6594ee1101bf0fd82c15c2726526b84f0f"),
    "assets/asterion/writing-library-graphs-v2.json": ("Writing writing-library-graphs v2", "ca2478546f87f5512d4cff35bc32ee1355ea1cc4d93ab253ca050b7af3462760"),
    "assets/asterion/writing-library-graphs-v3.json": ("Writing writing-library-graphs v3", "e0fc51aade578f1d287a7cf04700bdbf2450aac1c1be4bc8be47ce8c09b63c0c"),
    "assets/asterion/writing-library-graphs-v4.json": ("Writing writing-library-graphs v4", "2179845b2ace4c0d20b6f4fde5cbc9ea26ae6a8c278df94164eeacb71f09e51f"),
    SOUND_GRAPH: ("Sound", SOUND_SHA),
    IMAGE_GRAPH: ("Image", IMAGE_SHA),
    RADIOMETRIC_GRAPH: ("Radiometric", RADIOMETRIC_SHA),
    GEOMETRY_GRAPH: ("Geometry", GEOMETRY_SHA),
    ANIMATION_GRAPH: ("Animation", ANIMATION_SHA),
    RECOGNITION_GRAPH: ("Recognition legacy", RECOGNITION_SHA),
    "assets/asterion/recognition-graphs-v2.json": ("Wider 2D recognition", "bd84af8ade9bfcc3baf6bf62e6c7ab6940af54928794d890866c352d4279b568"),
    "assets/asterion/recognition-library-graphs-v1.json": ("Recognition visual encoder", "4c2cea31b07b8d4f67f2ab98e1b503b1f72e4e487dc2e7076e16fb4eedd639b6"),
    "assets/asterion/recognition-graphs-wide-v1.json": ("Recognition serving wide", "686072da693054a6878944decaf92f5b9745adb43c742d1a3a9d97ef0e7b0db8"),
    "assets/asterion/recognition-library-graphs-wide-v1.json": ("Recognition visual encoder wide", "aeae50cf382e6e3dd911ab59a996d80556057614919453ee1361848c572e16c7"),
    "assets/asterion/recognition-graphs-deep-v1.json": ("Recognition serving deep", "1e42366f933c6eb67fbe6a0c4461c3a303929ab2e73cbd35c90a72c92418026c"),
    "assets/asterion/recognition-library-graphs-deep-v1.json": ("Recognition visual encoder deep", "a4ef4368d7400f855350bef15cb7b31fe0cb44b45baab987afa5da0f2a2576a1"),
    "assets/asterion/recognition-graphs-massive-v1.json": ("Recognition serving massive", "0a310881a4d344ed343f32b43d1a25a9600bba633976f32fca61211791f04aca"),
    "assets/asterion/recognition-library-graphs-massive-v1.json": ("Recognition visual encoder massive", "f81ea8ce04bc3925a25e89f702dfeeaae91cc4ad709d7ee520263d2449d48ac9"),
}


# Current continuation banks carry committed, explicitly reviewed symbolic graphs
# and authored numerical exercises only. The first hash pins APK/source bytes;
# the second also pins the canonical decompressed graph required by the consumer.
# Neither an unexpected asset nor a newly authored personal parameter store can
# enter this namespace just because it happens to be in the checkout.
NEXUS_CONTINUATION_GRAPHS = {
    'assets/asterion/creator-construction-pairs-v1.json': ('471a7d8866bc5c97887274986d345829eeae1e47de10622b00e2aaede5cab53a', '471a7d8866bc5c97887274986d345829eeae1e47de10622b00e2aaede5cab53a'),
    'assets/asterion/creator-graphs-v10.json': ('c95e3bd4570a441692c46d99123abeb14c131a120c4f85732256be67dce91c4b', 'c95e3bd4570a441692c46d99123abeb14c131a120c4f85732256be67dce91c4b'),
    'assets/asterion/creator-graphs-v8.json': ('07d9b6d246677cb087a3917d89915c3787b1408a7cfdac3f9c740dfd2e0f2db8', '07d9b6d246677cb087a3917d89915c3787b1408a7cfdac3f9c740dfd2e0f2db8'),
    'assets/asterion/creator-graphs-v9.json': ('d030639738666f5e9d75af257669c8206800919d26f3b90dc674f7ed4c2060d8', 'd030639738666f5e9d75af257669c8206800919d26f3b90dc674f7ed4c2060d8'),
    'assets/asterion/recognition-graphs-frontier-v1.json': ('cc714ce87ba2cc0c434756a1d04ff1eacb6920fb9fa9cc20a64bb090694d79e6', 'cc714ce87ba2cc0c434756a1d04ff1eacb6920fb9fa9cc20a64bb090694d79e6'),
    'assets/asterion/recognition-graphs-studio-v1.json': ('be4331100ee4ad6bb0dd4dd251ba20eb0525ed6dbd8df75a2dccdd7842e16c37', 'be4331100ee4ad6bb0dd4dd251ba20eb0525ed6dbd8df75a2dccdd7842e16c37'),
    'assets/asterion/recognition-library-graphs-frontier-v1.json': ('ebd29ee8608b451eed6f8793b35f8a78dce8e6fbe10b1083d0d8d66e6d95d93d', 'ebd29ee8608b451eed6f8793b35f8a78dce8e6fbe10b1083d0d8d66e6d95d93d'),
    'assets/asterion/recognition-library-graphs-studio-v1.json': ('52166b04f69fbcd619ff2b62b987b263883dbd472ac7ab84e8ddf7ef1658fede', '52166b04f69fbcd619ff2b62b987b263883dbd472ac7ab84e8ddf7ef1658fede'),
    'assets/asterion/voice-graphs-concert48k-v1.json': ('c13c9551d46abd67522236fd9b8c768921a4da50cb6a98378954037641ac4f43', 'c13c9551d46abd67522236fd9b8c768921a4da50cb6a98378954037641ac4f43'),
    'assets/asterion/voice-graphs-concert48k-v2.json.gz': ('a9226addf79a21564dadd0d94a5cef058a8733afff1c6faf8a15d8e5094d4dc9', '20b7b53e0ab41d3f5f3d396ee606b7e937e05c493e901689e265e68263fe21d2'),
    'assets/asterion/voice-graphs-concert48k-v3.json.gz': ('d199f04bd20a0c46d41e3975cfb8648dd6d85ab230f71e5830d5eb881eb1a6a9', '9666d480d3c67658704c6ffbc758113fa7a69d3871c3e6877156e3489efd4379'),
    'assets/asterion/voice-graphs-concert48k-v4.json.gz': ('93abd04a289b9b8a65df9746d108fb0c89724064763c32cab9a7974136765b7c', '1a9b13c37168a77fc0b76c5de31975a387a4b8f37367e54c7b0e1287143b33b5'),
    'assets/asterion/voice-graphs-concert48k-v5.json.gz': ('9a7449d43e84ce1e52d7acc8839e6bea849427fdd55c6f54a19b961af122ca08', 'f213169c2f30e755e4aa096e5317dc14afbcb51bbf8bac7396763c1afdc8c721'),
    'assets/asterion/voice-graphs-concert48k-v6.json.gz': ('2d9affb0fedfccbf89bf6b6537805706f94d7d25123b710594e708dc5a39aaf0', '6adab990c29fac315ff65f59bd7dd01e30d15db26aace817d1d450bc0e2e6ba2'),
    'assets/asterion/voice-graphs-concert48k-v7.json.gz': ('e7bc4d539e5b0059256034d9eb815991c70a34e578e3e5c8a724f608c96b6023', '55eb51e714c0ea3e0c23a7402f1c8f9351e0631ead27f0354abc25bc57875fb1'),
    'assets/asterion/voice-graphs-concert48k-v8.json.gz': ('48db8f43c9119c129fced47e52a996f595041b88f2ce32052edb62e67448fed3', '1bd9eebc8be96909e1ba3af25efc838d1f2fff790ba6f860f7adc4ffea95cb2b'),
    'assets/asterion/voice-graphs-concert48k-v9-delivery.json.gz': ('e3fe60519b95aec59618209bce67be45e24405a7b3de7d18ed70c06d979bd843', '1ab8e73e836a58fdbf5e009d05da26acba35e3c49447ec67a8aa76d53e301b93'),
    'assets/asterion/voice-graphs-concert48k-v9-mixed-codec.json.gz': ('a32492ad69317200f3914f762e7f5afe9421e1820520117b8caf96351948fe36', '9ab4f87c589c5c6370d985c0e6b14d9cd2f06b221b832e015405a38f5bf4f4b2'),
    'assets/asterion/voice-graphs-concert48k-v9.json.gz': ('2862f71708a1a557d889d7a21ab8bfcb4374402dd44c854d9268a95b9e6ae75a', '0eb0e728e3d39680b693aeb773de11b836d95d6cbf885dbb51a860ba6e8e7947'),
    'assets/asterion/voice-graphs-orchestral48k-v1.json.gz': ('ade8896dbebd541d17ab2b21b661954b530c3ca9399dc3314901b96c2d4e1331', 'e0d9f95b718b4c6cad82bfed771d0e3884e318697ebb2a074678a52db9e159e4'),
    'assets/asterion/voice-graphs-orchestral48k-v2-delivery.json.gz': ('fe7e7b9da7951304b3dc5ec22b1845f810efe70e86f042f9cb1a8381f430eb37', '30a7fc6203d533eac248a32c27cfab1b3ec9e1b8415f3402507d215654702d6e'),
    'assets/asterion/voice-graphs-orchestral48k-v2-mixed-codec.json.gz': ('c87227d9e22c4534ee9e245a5a1a6e5c9cff4861be9ee1b3b47dd27fea97beb8', '1aedde01183685dc262c4f1b2d08a98bcbd2746f752330551a8201515deadeb5'),
    'assets/asterion/voice-graphs-orchestral48k-v2.json.gz': ('29cdb41c18d01623f9b72ec6f796627d56622d5caf5d52e7709821fffb0956f4', '0a432e7f43f4d95805e0ec1d054785001dcd39e26f3eefdabeae5b9902f9b79c'),
    'assets/asterion/voice-graphs-studio48k-v10.json.gz': ('cbbe2590a3f6419d86878d9ebfdb5e41fe60234cc6e40f0278c4ba4163eab7ce', '74cb6e43c725c8d3ae11b0b7e1aa9a31cd3abb21322a6398ba3077fb69c4ef87'),
    'assets/asterion/voice-graphs-studio48k-v11-delivery.json.gz': ('21c953b30a607bde70857648f9bc7fd223ae6a8056326d584477557654b3bc56', '6c406db365e5864c1d6159dde8a405bf3ad0e0c0b79fc5df8e90df9caa355b95'),
    'assets/asterion/voice-graphs-studio48k-v11-mixed-codec.json.gz': ('cb3bb1abd66a6acb4a0eaa901e278a106ddf5c39861640afc7bc0d3823c21a42', '73081b6381d5d5fdd8b2f2fa1b3a9304661f78666e7f472aa4c1e97bcb063372'),
    'assets/asterion/voice-graphs-studio48k-v11.json.gz': ('7d04b02b7e7dbf4f32643bfc2ca2a541bc09d644cf4865d44291e0b4512110b4', '341d6483bef9703c782501c4e2f73aa771e2d881bce982b840d4920db23cada4'),
    'assets/asterion/voice-graphs-studio48k-v3.json': ('7e3f9eeb7042d7be23250262ceffb66f147e7945a9d44c445f7e9bcb5b7f0889', '7e3f9eeb7042d7be23250262ceffb66f147e7945a9d44c445f7e9bcb5b7f0889'),
    'assets/asterion/voice-graphs-studio48k-v4.json.gz': ('7884a2f1ed104304f5e9369234363e019785ffc8f6d7e66ec72898cc36cbc631', 'a6f859612d8d86ba1c2974298c46d2b67099ecdebaf3a3aaad21b58976032b21'),
    'assets/asterion/voice-graphs-studio48k-v5.json.gz': ('174a4f04cff41d79e9908af5f6b2f222236138c6766b588575bcdfb28c61cecf', '353abf0374c60e22b955fbf46d969b26c026498e2840f9dad3591ef7a50b4d4c'),
    'assets/asterion/voice-graphs-studio48k-v6.json.gz': ('61c73403f663317c721c22542c8ef68ae44e6482403576725d214cdbbfd8cd4f', '639eeced10fb8f8a466cde0cf8ba877ce73695b9d2be0535a2df3cdb41df98c6'),
    'assets/asterion/voice-graphs-studio48k-v7.json.gz': ('a4544c078028105a15242155d69c91f171aebe2a2877b5057f37519d3c39cf6f', '3d98ab9ce8c0d2eed9fb8a0acf8e98f9cdb48c9ede54e69bb64a51a4be6be767'),
    'assets/asterion/voice-graphs-studio48k-v8.json.gz': ('d853f550c4c83478c1223f7ff6c88fcee4e0a1df6a7eecb5783f2c449095d288', '21490a8e145ed556161f6f0540239d498a561de753e35a882cff5e172b9cda0c'),
    'assets/asterion/voice-graphs-studio48k-v9.json.gz': ('faad8e7383d31e562172f1be4f211136eb2f4324bdbfac6ef4dc5b31f7eda5b4', '541446252a648648f56a0d25621ede7f8edda567be2690ab0b0a1bbbf30ee8c1'),
    'assets/asterion/voice-graphs-symphonic48k-v1.json': ('a93b44866d44f254c25f0d2472ae9f5ac76b65874c1a0503711c5d476535ecd2', 'a93b44866d44f254c25f0d2472ae9f5ac76b65874c1a0503711c5d476535ecd2'),
    'assets/asterion/voice-graphs-symphonic48k-v2.json.gz': ('8c59355ac60d9228e23c2346481559aa47164351921a9d9bcc4891fb5a2dd892', '90432b136ac8d68d4c6bc04cd9ccdc0a5b828e3e07541cc435728afecc1ea139'),
    'assets/asterion/voice-graphs-symphonic48k-v3.json.gz': ('810efef03a07477278d3d3ab785af0d71a3fcca44ebdcd9dab078f4c9bdb17b8', '72f84e023fe446ac75092f05d9797ce915932acd244978e2f17e32fd5f67169e'),
    'assets/asterion/voice-graphs-symphonic48k-v4.json.gz': ('17fee96bc649ff729e16dcbb366c2fc6bebf562170872499cc21afeedfcf7c3d', '29ffa5ccc8583c18af310d7b70329bdad5c5c6d3a5c07d0820302373403ef515'),
    'assets/asterion/voice-graphs-symphonic48k-v5.json.gz': ('d0672995244e54e90b61f8922ae873c19fabc9542d6fe9e56f3bb27ca3148a32', 'd00e7f603b0e2d2b85ee4e69513242d303781a1347fccb773848fd62bf80aa04'),
    'assets/asterion/voice-graphs-symphonic48k-v6.json.gz': ('b1dc3a7b88d157b758c7df2cf7944a78d1bfa84707799b175cccb5695ae3036c', 'c6991e63fc72690e7d4c0759e4b0e28bdda10bc117001042f084bcab4cd3e44d'),
    'assets/asterion/voice-graphs-symphonic48k-v7.json.gz': ('6d29680c45409867daaec5a7c1319819ba8a8e6b6fe033af03a9cc7454561b79', 'deea5ded4bca2522883f782c54410034777eca8968342ce68eca3c7c10b14f4d'),
    'assets/asterion/voice-graphs-symphonic48k-v8.json.gz': ('874ba1fffd34954c81231e5a411306f59dbf1b7474d8e94fadc228cad15b6775', '41da3f67d30478a2a24129446eb2b9ce5742c1947c5bf46ec5909624ef6652d6'),
    'assets/asterion/voice-graphs-symphonic48k-v9-delivery.json.gz': ('c554144b7c0df4be9eb92bd8a9dc8a91bd00302e9e293ffb35bddb3f209c9513', '572ae4bd44ee8753e26e9aecc2ccba90c52171a97f8e7b7e7b1afdc805e8b113'),
    'assets/asterion/voice-graphs-symphonic48k-v9-mixed-codec.json.gz': ('fc46b5721ed624df1890f35916cb805b75f434a9845e0bf5b6c11ff1784fe000', '146b19022e8da951376dd82a9f85d8ad6aea8156f5a9e1698b891367e118e1f1'),
    'assets/asterion/voice-graphs-symphonic48k-v9.json.gz': ('4899cb1989c52ed80920241f3ae8ed1614d896c54b7722a3c30e6406d064409f', 'bfdd66c1fad53686451c61c9d43faac2733f414686a386dd017932570ca79e94'),
    'assets/asterion/voice-studio-acoustic-lab.json': ('282a28ae45caff9b99938d1d0cd1b04a81a717dca5f272005b4eed8179d07ee7', '282a28ae45caff9b99938d1d0cd1b04a81a717dca5f272005b4eed8179d07ee7'),
    'assets/asterion/voice-studio-spectral-lab.json': ('698d63239a176a6ed7a1afb7c2133659ac3d3664471d16161e83dd9c4616c36f', '698d63239a176a6ed7a1afb7c2133659ac3d3664471d16161e83dd9c4616c36f'),
    'assets/asterion/writing-graphs-v5.json': ('e7a72a9d9ef94f8a3768636ec44b2e5ec7b3918c8f000d2e2344cb4d7b323d1d', 'e7a72a9d9ef94f8a3768636ec44b2e5ec7b3918c8f000d2e2344cb4d7b323d1d'),
    'assets/asterion/writing-graphs-v6.json': ('54f28cfe6c67a195f259fa4591ecd7545932528d176ea5c8903a39b220558a41', '54f28cfe6c67a195f259fa4591ecd7545932528d176ea5c8903a39b220558a41'),
    'assets/asterion/writing-graphs-v7.json': ('3b0cf260be43c62d71be90040c14bab64718bd51738713cf6f079639c937d029', '3b0cf260be43c62d71be90040c14bab64718bd51738713cf6f079639c937d029'),
    'assets/asterion/writing-library-graphs-v5.json': ('ed9c471cbf14b27f65bb6f5ee3d5d12588c55b544d8b070e6063ec6becab365b', 'ed9c471cbf14b27f65bb6f5ee3d5d12588c55b544d8b070e6063ec6becab365b'),
    'assets/asterion/writing-library-graphs-v6.json': ('b313ceff9bb5e816ceff18ebe1afae0bb739d56dc5dee78f6b59e23e1d904ed2', 'b313ceff9bb5e816ceff18ebe1afae0bb739d56dc5dee78f6b59e23e1d904ed2'),
    'assets/asterion/writing-library-graphs-v7.json': ('9177ef377e8d97315a508a00ef1fad3f71db0cf6926678a48cd56a2dc79c81e1', '9177ef377e8d97315a508a00ef1fad3f71db0cf6926678a48cd56a2dc79c81e1'),
}
ALL_NEXUS_GRAPH_PINS = {name: pin for name, (_, pin) in NEXUS_GRAPHS.items()} | {
    name: pin for name, (pin, _) in NEXUS_CONTINUATION_GRAPHS.items()}

# Finite independently authored public source curricula, not personal
# training data, learned parameter packages or approved creative outputs.
# Pin the exact manifests and every complete original/shard below. Runtime
# remains the same authenticated private acquisition and qualification path.
PUBLIC_COURSE_MANIFESTS = {
    "neutral-visual": ("nexus.neutral-visual-public-corpus/1", "bdad7589312e29e52a9afae207051b3184e64fb86387071ec39056ba84326f23", "files"),
    "neutral-sound": ("nexus.neutral-sound-public-corpus/1", "be46009b048bd94f2d08fc17839e950c57749d459d07497e72d88e51d692ca17", "files"),
    "geometry-neutral-originals-v1": ("nexus.neutral-geometry-originals/1", "067e4666c35b074dd46c6e66f5aa48097ad6758d7f667e6b3ca09bca6b1a3922", "originals"),
    "animation-neutral-originals-v1": ("nexus.neutral-animation-originals/1", "479a4aed8c8be9ec0b1a2860e6274a6190740611798387eb6faf44b53d5ec54b", "originals"),
    "neutral-voice": ("nexus.neutral-voice-public-corpus/1", "3ffa1ee26f51dba5c4aa17dfa05efa42737ef7ab0cde003ed61448d709f2fda5", "files"),
}
PUBLIC_WRITING_COURSES = {
    "writing-neutral-originals-v1.json": ("nexus.neutral-writing-original-course/1", "cc963bf6ee9749e1b3bb0590f3c90e67055ad2b17c2fb702d7d268eaa985a3a3"),
    "writing-neutral-contrast-v2.json": ("nexus.neutral-writing-contrast-course/2", "911e76467815eb51e165f4fbc2515619078667946ddea85475d5e290e4f04e8c"),
}

METHODOLOGY_ROOT = "assets/nexus-owner-methodologies/"
METHODOLOGY_MANIFEST_PIN = "cdc091173f6499e9c0e06b0c8c2d8319dafcd60d3329a9c4d57cc7d22392e324"
METHODOLOGY_NAMESPACES = {
    'character': '526907ae-5640-49d5-94c1-10ae1cf28836',
    'theme': '898739a6-7dc7-478f-937a-a1eeadd4d047',
    'outfit': '6b8713b3-5fc0-432a-adbc-d69377db0985',
    'weapon': 'f2252233-c3f2-4c36-a86b-826f7c12fca0',
    'creature': 'd660abdf-381e-43bc-9b6b-d7b620ed4992',
    'transformation': '64c58f23-65e0-4370-80a7-9842ba960e6c',
    'mutation': '6c822019-0b27-44f7-9743-85e27fd945c4',
    'alternateuniverse': 'cc63fb42-8897-4a2d-b1ef-d14f455883aa',
    'feminisation': '620d1126-b8a5-4ebf-bf64-787c2241bdb5',
}


def file_hash(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()

def entry_hash(apk, name):
    with apk.open(name) as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()

def public_course_assets(app=APP):
    """Admit only pinned public original byte rosters, including all shards.

    Never trust a new local manifest, unverified media, a private learned
    edition, or an unexpected file under the public course directory. The
    exact original stream is reassembled in the hash state, not materialized.
    """
    root = app / "asterion"
    entries = {}
    def pinned_json(path, schema, pin):
        runtime.require(path.is_file() and not path.is_symlink() and file_hash(path) == pin,
                        "Missing or changed public course source: " + str(path))
        value = runtime.read_meta(path)
        runtime.require(value.get("schema") == schema, "Public course schema differs: " + str(path))
        return value
    for name, (schema, pin) in PUBLIC_WRITING_COURSES.items():
        path = root / name
        pinned_json(path, schema, pin)
        entries["assets/asterion/" + name] = path
    for directory, (schema, pin, roster_key) in PUBLIC_COURSE_MANIFESTS.items():
        course = root / directory
        runtime.require(course.is_dir() and not course.is_symlink(), "Missing actual public course directory: " + directory)
        manifest = course / "manifest.json"
        rows = pinned_json(manifest, schema, pin).get(roster_key, [])
        runtime.require(isinstance(rows, list) and rows, "Missing independently sourced public original roster: " + directory)
        prefix = "assets/asterion/" + directory + "/"
        required = {prefix + "manifest.json": manifest}
        families = set()
        identities = set()
        source_roster = []
        speech_roles = {}
        for row in rows:
            if directory == "animation-neutral-originals-v1":
                model = row["model"]
                name = model["file"]
                family = row["family"]
                licenses = set(row["licenses"])
                runtime.require(bool(licenses) and licenses <= {"CC0-1.0", "CC-BY-4.0"} and bool(row["credit"])
                                and row["rightsSource"].startswith("https://") and row["rightsTerms"].startswith("https://")
                                and name.lower().endswith(".glb"), "Exact independent public animation authority differs: " + name)
                members = row["originalMembers"]
                runtime.require(isinstance(members,list) and members and len({m["file"] for m in members}) == len(members)
                                and all(m["sourceUrl"].startswith("https://") for m in members),
                                "Incomplete original animation byte roster: " + name)
                if row["conversion"] == "original-glb":
                    runtime.require(len(members) == 1 and all(members[0][field] == model[field] for field in ("file","bytes","sha256")),
                                    "Original animation model does not match exact source: " + name)
                    source_roster.extend(members)
                elif row["conversion"] == "byte-preserving-buffer-consolidation/1":
                    runtime.require(name not in {m["file"] for m in members} and any(m["file"].lower().endswith(".gltf") for m in members),
                                    "Derived animation model lost its complete original components: " + name)
                    source_roster.extend(members)
                    source_roster.append(model)
                else:
                    runtime.require(False,"Unknown public animation byte conversion: " + name)
            else:
                name = row["file"]
                source_roster.append(row)
                if directory == "neutral-visual":
                    runtime.require(row["profile"] in {"E01", "E02"} and row["license"] in {"PDM-1.0", "CC0-1.0"},
                                    "Public visual source authority differs: " + name)
                    family = (row["profile"], row["family"])
                elif directory == "neutral-sound":
                    runtime.require(row["recordingLicense"] == "CC0-1.0" and row["scoreEditionYear"] <= 1931
                                    and row["scoreReferenceOnly"] is True and row["mime"] == "audio/ogg",
                                    "Exact independent public sound recording authority differs: " + name)
                    family = row["composer"]
                elif directory == "neutral-voice":
                    runtime.require(row["audioLicense"] in {"CC0-1.0", "CC-BY-4.0"}
                                    and row["transcriptLicense"] in {"CC-BY-2.0-FR", "source-public-lexical-label"}
                                    and row["role"] in {"construction", "sealed"} and row["mime"] in {"audio/mpeg", "audio/wav", "audio/x-wav"}
                                    and all(row[k] for k in ("speakerCredit","transcript","transcriptCredit","audioAttributionUrl","audioLicenseUrl","sourcePage","recordingUrl")),
                                    "Exact independent public voice attribution or source scope differs: " + name)
                    family = row["speakerCredit"]
                    runtime.require(speech_roles.setdefault(family,row["role"]) == row["role"],
                                    "Voice speaker occurs in both construction and sealed evaluation: " + family)
                else:
                    runtime.require(row["license"] == "CC0-1.0" and name.lower().endswith(".glb"),
                                    "Public geometry source authority differs: " + name)
                    family = row["family"]
            runtime.require(directory == "neutral-voice" or family not in families, "Repeated independent public source family: " + name)
            families.add(family)
        for row in source_roster:
            name = row["file"]
            runtime.require(name == pathlib.PurePosixPath(name).name and name == pathlib.PureWindowsPath(name).name
                            and name not in identities, "Invalid or repeated public original name: " + name)
            identities.add(name)
            split = row.get("parts")
            parts = split if split is not None else [row]
            runtime.require(isinstance(parts, list) and parts, "No original byte transport parts: " + name)
            original = hashlib.sha256()
            total = 0
            for i, part in enumerate(parts):
                member = part["file"]
                expected = name if split is None or (directory == "neutral-visual" and len(parts) == 1) else f"{name}.part{i:03d}"
                runtime.require(member == expected and prefix + member not in required,
                                "Unexpected/repeated public original shard: " + member)
                path = course / member
                runtime.require(path.is_file() and not path.is_symlink() and 0 < part["bytes"] == path.stat().st_size
                                and (split is None or part["bytes"] <= 512 << 10),
                                "Missing or changed public original shard: " + member)
                digest = hashlib.sha256()
                with path.open("rb") as stream:
                    while block := stream.read(128 << 10):
                        original.update(block)
                        digest.update(block)
                        total += len(block)
                runtime.require(digest.hexdigest() == part["sha256"], "Public original shard pin differs: " + member)
                required[prefix + member] = path
            runtime.require(total == row["bytes"] and original.hexdigest() == row["sha256"],
                            "Complete independent public original pin differs: " + name)
        runtime.require(len(families) >= 3, "Independent public source population is absent: " + directory)
        if directory == "neutral-visual":
            runtime.require(all(sum(f[0] == profile for f in families) >= 3 for profile in ("E01", "E02")),
                            "Independent public visual profile families are absent")
        if directory == "neutral-voice":
            runtime.require(all(sum(value == role for value in speech_roles.values()) >= 2 for role in ("construction","sealed")),
                            "Independent speaker-separated voice evaluation is absent")
        actual = {prefix + p.relative_to(course).as_posix() for p in course.rglob("*") if p.is_file() or p.is_symlink()}
        runtime.require(actual == set(required), "Unexpected source files in pinned public course: " + directory)
        entries.update(required)
    return entries


def source_assets(fusion=FUSION, app=APP):
    entries = {f"assets/{name}": fusion / name for name in (
        "bundled_ppocrv5_cjk.zip", "bundled_ppocrv5_korean.zip",
        "nexus_reference_knowledge/series_1623_entries.json")}
    manifest_path = fusion / TAXONOMY / "manifest.json"
    manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    assert manifest["taxonomy_entries"] == 1278 and manifest["series_entries"] == 1621
    assert manifest["character_knowledge_complete"] is False
    assert len(manifest["files"]) == 16
    entries[f"assets/{TAXONOMY}/manifest.json"] = manifest_path
    for name, metadata in manifest["files"].items():
        assert pathlib.PurePosixPath(name).name == name
        source = fusion / TAXONOMY / name
        assert file_hash(source) == metadata["sha256"], name
        entries[f"assets/{TAXONOMY}/{name}"] = source
    translations = {"ja":("Xenova/opus-mt-ja-en","1a906cfaaf7c8f4193f67f5885c082aa6dbd9d16"),
        "ko":("Xenova/opus-mt-ko-en","d9fa1ac6008242100fecb4fff9b0a5917a1be81f"),
        "zh":("Xenova/m2m100_418M","9c374f0b7aca709787cea97b047bfbbd1559d177")}
    for language, (repo, revision) in translations.items():
        model = app / "translation-models" / language
        admitted = runtime.read_meta(model / "manifest.json")
        runtime.require(admitted.get("language") == language and admitted.get("repo") == repo
                        and admitted.get("revision") == revision and admitted.get("reference_smoke_passed") is True
                        and set(admitted.get("sha256", {})) == set(TRANSLATION_FILES) - {"manifest.json"},
                        "Translation model lacks exact pinned reference admission: " + language)
        for name in TRANSLATION_FILES:
            relative = f"translation-models/{language}/{name}"
            source = app / relative
            if name != "manifest.json":
                runtime.require(file_hash(source) == admitted["sha256"][name], "Translation model bytes differ: " + relative)
            entries[f"assets/{relative}"] = source
    ovest_root = app / "ovest-models/whisper-small-int8"
    ovest_manifest = json.loads((ovest_root / "manifest.json").read_text(encoding="utf-8"))
    assert ovest_manifest["revision"] == ovest.REV
    for name, (_, size, sha) in ovest.FILES.items():
        assert ovest.matches(ovest_root / name, size, sha), name
        entries[f"assets/ovest-models/whisper-small-int8/{name}"] = ovest_root / name
    for name in ("manifest.json", "LICENSE-OVEST-Whisper.txt"):
        entries[f"assets/ovest-models/whisper-small-int8/{name}"] = ovest_root / name
    runtime.require({p.name for p in ovest_root.iterdir() if p.is_file()} == set(ovest.FILES) | {"manifest.json", "LICENSE-OVEST-Whisper.txt"},
                    "Unexpected or partial OVEST assets in release source")
    for name in ("transnetv2.onnx", "transnetv2.json", "LICENSE-TransNetV2.txt"):
        entries[f"assets/video-models/{name}"] = app / "video-models" / name
    wheel = "yt_dlp-2026.10.26-py3-none-any.whl"
    entries[f"assets/{wheel}"] = app / wheel
    for name in ALL_NEXUS_GRAPH_PINS:
        entries[name] = app / name.removeprefix("assets/")
    entries.update(public_course_assets(app))
    entries.update(methodology_assets(app))
    return entries


def verify_asterion_assets(apk, sources, expected_runtime):
    """Keep the shipped Nexus topologies separate from Files and private studies."""
    namespace = "assets/asterion/"
    actual = {name for name in apk.namelist() if name.startswith(namespace) and not name.endswith("/")}
    upstream = {name for name in expected_runtime if name.startswith(namespace)}
    graphs = set(ALL_NEXUS_GRAPH_PINS)
    public = public_course_assets()
    runtime.require(graphs.isdisjoint(upstream) and graphs.isdisjoint(public) and upstream.isdisjoint(public)
                    and actual == upstream | graphs | set(public),
                    "APK Asterion asset inventory differs from the admitted runtime and Nexus source")
    for name, canonical in public.items():
        source = sources.get(name)
        runtime.require(source == canonical and source.stat().st_size == apk.getinfo(name).file_size
                        and file_hash(source) == entry_hash(apk, name),
                        "APK changed a pinned independent public course source: " + name)
    for name, pin in ALL_NEXUS_GRAPH_PINS.items():
        source = sources.get(name)
        runtime.require(source is not None and source.is_file() and not source.is_symlink()
                        and source.stat().st_size == apk.getinfo(name).file_size
                        and file_hash(source) == pin == entry_hash(apk, name),
                        "APK graph differs from the approved Nexus operators: " + name)
        if name.endswith(".gz"):
            with gzip.open(source, "rb") as decoded:
                logical = hashlib.file_digest(decoded, "sha256").hexdigest()
            runtime.require(logical == NEXUS_CONTINUATION_GRAPHS[name][1],
                            "Canonical graph differs from its approved runtime pin: " + name)


def methodology_assets(app=APP):
    root = app / "nexus-owner-methodologies"
    manifest_path = root / "manifest.json"
    runtime.require(manifest_path.is_file() and not manifest_path.is_symlink()
                    and file_hash(manifest_path) == METHODOLOGY_MANIFEST_PIN,
                    "Missing or changed exact owner methodology manifest")
    manifest = runtime.read_meta(manifest_path)
    packages = manifest.get("packages", [])
    runtime.require(manifest.get("schema") == "nexus.owner-methodology-bundle/1"
                    and len(packages) == len(METHODOLOGY_NAMESPACES)
                    and {row.get("source"): row.get("namespace") for row in packages} == METHODOLOGY_NAMESPACES,
                    "All nine exact owner methodology identities must ship")
    entries = {METHODOLOGY_ROOT + "manifest.json": manifest_path}
    for row in packages:
        compressed = bytearray()
        for i, chunk in enumerate(row["chunks"]):
            name = chunk["asset"]
            runtime.require(name == f'{row["source"]}.json.gz.{i:04d}',
                            "Unexpected or reordered owner methodology chunk")
            path = root / name
            runtime.require(path.is_file() and not path.is_symlink()
                            and 0 < path.stat().st_size == chunk["bytes"] <= 128 << 10
                            and file_hash(path) == chunk["sha256"],
                            "Missing or altered methodology chunk: " + name)
            compressed.extend(path.read_bytes())
            entries[METHODOLOGY_ROOT + name] = path
        runtime.require(len(compressed) == row["compressedBytes"]
                        and hashlib.sha256(compressed).hexdigest() == row["compressedSha256"],
                        "Owner methodology compressed payload differs: " + row["source"])
        raw = gzip.decompress(compressed)
        runtime.require(len(raw) == row["bytes"] and hashlib.sha256(raw).hexdigest() == row["sha256"],
                        "Owner methodology uncompressed payload differs: " + row["source"])
        literal = runtime.parse_meta(raw)
        runtime.require(literal.get("profile") == "K02" and literal.get("namespace") == row["namespace"],
                        "Owner methodology payload identity differs: " + row["source"])
    actual = {METHODOLOGY_ROOT + p.relative_to(root).as_posix() for p in root.rglob("*") if p.is_file()}
    runtime.require(actual == set(entries), "Unexpected source files in owner methodology package directory")
    return entries


def verify_methodology_assets(apk, sources):
    required = methodology_assets()
    actual = {name for name in apk.namelist() if name.startswith(METHODOLOGY_ROOT) and not name.endswith("/")}
    runtime.require(actual == set(required), "APK owner methodology inventory differs from all nine exact sources")
    for name, canonical in required.items():
        source = sources.get(name)
        runtime.require(source == canonical and source.stat().st_size == apk.getinfo(name).file_size
                        and file_hash(source) == entry_hash(apk, name),
                        "APK changed exact owner methodology bytes: " + name)


def verify_native_abi_inventory(apk, profile):
    _, expected = runtime.runtime_profile(profile)
    actual = {name.split("/")[1] for name in apk.namelist()
              if name.startswith("lib/") and name.endswith(".so") and len(name.split("/")) >= 3}
    # ARM64-only profiles must never carry another ABI. Preserve the existing
    # desktop dual-package behavior, which can include additional third-party
    # library ABIs, while the actual Files runtime closure stays exactly pinned.
    if len(expected) == 1:
        runtime.require(actual == expected, "APK native ABI set differs from admitted " + profile + " profile")
    runtime.require(all(f"lib/{abi}/libasterion_store.so" in apk.namelist() for abi in expected),
                    "APK is missing the Asterion runtime for a required ABI")


def verified_runtime(sdk=SDK_OUTPUT):
    profile = runtime.read_meta(sdk / runtime.FILES[3])["profile"]
    handoff = runtime.verify_record(ROOT, sdk, profile)
    receipt = runtime.read_meta(sdk / runtime.FILES[1])
    expected = {}
    with zipfile.ZipFile(sdk / runtime.FILES[0]) as aar:
        for record in receipt["libraryReceipts"]:
            member = "jni/" + record["abi"] + "/" + record["name"]
            expected[member.replace("jni/", "lib/", 1)] = (record["bytes"], record["sha256"])
        for member in aar.namelist():
            if member.startswith("assets/asterion/") and not member.endswith("/"):
                expected[member] = (aar.getinfo(member).file_size, entry_hash(aar, member))
    runtime.require(expected[runtime.RECEIPT_ASSET][1] == handoff["receiptSha256"]
                    and runtime.sha(sdk / runtime.FILES[0]) == handoff["aarSha256"]
                    and runtime.sha(sdk / runtime.FILES[1]) == handoff["receiptSha256"],
                    "Runtime or production receipt changed during APK verification")
    return profile, handoff, expected

def verify_apk(path, sources, sdk=SDK_OUTPUT):
    profile, handoff, expected_runtime = verified_runtime(sdk)
    native = {"lib/arm64-v8a/libnexus_sentencepiece.so", "lib/arm64-v8a/libfilament-jni.so",
              "lib/arm64-v8a/libonnxruntime.so", "lib/arm64-v8a/libonnxruntime4j_jni.so"}
    with zipfile.ZipFile(path) as apk:
        names = apk.namelist()
        runtime.require(len(names) == len(set(names)), "Duplicate APK ZIP entries")
        verify_asterion_assets(apk, sources, expected_runtime)
        verify_methodology_assets(apk, sources)
        prefix = "assets/ovest-models/whisper-small-int8/"
        runtime.require({name for name in names if name.startswith(prefix) and not name.endswith("/")} ==
                        {name for name in sources if name.startswith(prefix)}, "Unverified OVEST package entries")
        runtime_members = {name for name in names if not name.endswith("/") and (
            name.startswith("assets/asterion/qairt/") or name == runtime.RECEIPT_ASSET
            or (name.startswith("lib/") and name.rsplit("/", 1)[-1] in runtime.RUNTIME | runtime.QNN))}
        runtime.require(set(expected_runtime) <= set(names) and runtime_members <= set(expected_runtime),
                        "APK runtime, ABI or V81 asset set differs from the admitted AAR")
        # The host constructor is separate from the immutable Files AAR.
        # Every admitted Files ABI must also carry its narrow JNI adapter.
        first_files = {entry.rsplit("/", 1)[0] + "/libnexus_first_files.so"
                       for entry in expected_runtime if entry.endswith("/libasterion_store.so")}
        runtime.require(first_files and first_files <= set(names), "Missing Nexus first-file construction adapter")
        assert not RETIRED_VISUAL_ASSETS.intersection(names), "Retired classifier assets in E08-only release"
        required = set(sources) | native | set(expected_runtime) | first_files
        assert required <= set(names), sorted(required - set(names))
        verify_native_abi_inventory(apk, profile)
        digests = {}
        for name in sorted(required):
            info = apk.getinfo(name)
            assert info.file_size > 0, name
            digest = entry_hash(apk, name)
            if name in sources:
                source = sources[name]
                assert source.is_file() and source.stat().st_size == info.file_size, name
                assert file_hash(source) == digest, f"APK asset differs from validated build input: {name}"
            if name in expected_runtime:
                size, expected = expected_runtime[name]
                runtime.require(size == info.file_size and digest == expected, "APK changed pinned runtime bytes: " + name)
            digests[name] = digest
        assert digests['assets/video-models/transnetv2.onnx'] == '43d4e5c404c8ae06f8cb5a196c13bebf739381d432ddb6bd2d9d3a488e77b436'
        return digests

def main():
    path = ROOT / "app/build/outputs/apk/release/app-release-unsigned.apk"
    runtime.require(len(sys.argv) == 2 and sys.argv[1] == runtime.git(ROOT, "rev-parse", "HEAD").decode("ascii"),
                    "Release revision must be the exact checked-out Nexus commit")
    handoff = runtime.read_meta(SDK_OUTPUT / runtime.FILES[3])
    digests = verify_apk(path, source_assets())
    runtime.require(handoff.get("qualificationFixtures") is False
                    and handoff == runtime.read_meta(SDK_OUTPUT / runtime.FILES[3])
                    and digests[runtime.RECEIPT_ASSET] == handoff["receiptSha256"],
                    "APK receipt is not the retained native handoff")
    receipt = {"commit": sys.argv[1], "sha256": file_hash(path),
               "bytes": path.stat().st_size, "signing": "unsigned_private_owner_signing_required",
               "model_components": sorted(digests), "component_sha256": digests,
               "native_runtime_handoff": handoff}
    (ROOT / "nexus-release-receipt.json").write_text(json.dumps(receipt, indent=2))
    print("Verified actual APK assets and native runtime components:", len(digests))

if __name__ == "__main__":
    main()
