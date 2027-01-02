package com.asterion.nexus

import java.io.File
import java.io.OutputStream
import java.lang.reflect.Modifier
import java.security.PublicKey
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/**
 * Same test for pinned source and admitted AAR classpaths. Never initialize
 * Files, run JNI, enroll a key or grant acquisition. The build independently
 * binds the gitlink/tree and checks mapped native exports on every ABI.
 */
class NexusCreatorRuntimeContractTest {
    private enum class Bridge { LEGACY, COMPONENT, INSPECTION, PAIRED_LOWERING, PAIRED_VERIFICATION, CREATOR_VERIFICATION }
    private val reviewed = mapOf(
        ("b24c607029e30522b4b81d03663621aba6ecb6a1" to "ac811c7b5e12ff61b634eaec011a7a1a08d2a97e") to Bridge.CREATOR_VERIFICATION,
        ("81c09906523215819560e954c8a0cad4233277e2" to "5de59d5f84a8751a896d0681d0ad06376fd4bb5c") to Bridge.CREATOR_VERIFICATION,
        ("a370cee36744b19442df2041ac11997d34b26909" to "7009c9c6e937bc9d9559d63aa26d6ee51aa583f7") to Bridge.CREATOR_VERIFICATION,
        ("31ff702d225e3f9ae38fc72f60f0f0a5182ffc25" to "3e4455b5282ab9d991dbf2716f551b45510ed064") to Bridge.CREATOR_VERIFICATION,
        ("4d67d1d581eb2bb1e8df3324c88e149c9e31b91d" to "6e74b3a6638bfe02beec5e4fbbb5110129c1c8dd") to Bridge.CREATOR_VERIFICATION,
        ("df074e7ccedf1b7f61f6f3e52ad6d8bf8b212b84" to "16b4bbf3c8ae3bafac8220bb7d7888ca40f2983e") to Bridge.CREATOR_VERIFICATION,
        ("d50d30479d99e441573b23931dab5e5f249764ca" to "dffabae1dcb23a4c9e0165051f70f2d50cc67c57") to Bridge.CREATOR_VERIFICATION,
        ("ddbd9f27a9c733f8e6e5d4f9894a3c0f5758530a" to "e39903d3febb7d661d59e477ad5d7c2a88dd18d7") to Bridge.CREATOR_VERIFICATION,
        ("d63206e8ab1102127d244b724ef04335f0d40877" to "4b04b552b65d08e79863a0d75bf313506d911a59") to Bridge.CREATOR_VERIFICATION,
        ("ea7023976ba33d90bbf06876fa7f871ccce78ffd" to "a11df86127af252735fcec7dd3311d5571e2cbf3") to Bridge.CREATOR_VERIFICATION,
        ("aceb9380dab291155cdb717b452e6dd7bca9e149" to "6efeb704224064873a11c859ad02780ff0473590") to Bridge.CREATOR_VERIFICATION,
        ("9d086888ceca0e993bc1e67fe31d4f378cfe777e" to "6580bdae978ed9e7c690aa6ab14b4fd1ac280b04") to Bridge.CREATOR_VERIFICATION,
        ("aab9829a6d78d1c40e8c43565253810e7cfd660f" to "8f85e2ae6fd4ce879deac9374313a4c6cb87eeda") to Bridge.CREATOR_VERIFICATION,
        ("fce398310572ad3dc818069e58e352da1c56a0f9" to "f3dd60281b66481960e7c9cc5f8cb79d154c2cf1") to Bridge.CREATOR_VERIFICATION,
        ("b12b85f82fc556a8acaf76f41d073730cddc05f2" to "6a48607451c22594abb7b4977d90414cfb1d349d") to Bridge.CREATOR_VERIFICATION,
        ("d4dd25d5107075861c5e0a4908bbede1ef500db3" to "3e427d0fd3044b04e29cabbe80091271e1926d67") to Bridge.CREATOR_VERIFICATION,
        ("879e395ecad4913d763a0c180c735c4b5676b1a1" to "be60d6ca24a17cbcc79d7309b2c24e3198eddda7") to Bridge.CREATOR_VERIFICATION,
        ("0c186039ed70397a644d278027a719c5e19d6f2f" to "44862ff4e1e25932cebbd1a23cc3e3aabe272b3c") to Bridge.CREATOR_VERIFICATION,
        ("a61e2809c0d5e684958c18bb5bf6ba814d05e094" to "d39d34531971764d8c45cc9c03d5d155ab9f24de") to Bridge.CREATOR_VERIFICATION,
        ("c4875d5b5da0441ff63887ee6b4b5108ffabcfdc" to "90d70e9bc6a077391219c30bb6ca56beeb705f97") to Bridge.CREATOR_VERIFICATION,
        ("435384cccbb04ec1fce65f4c03b42200cca1f0b3" to "b2fa36aabcdd1815542525ea43e339765f2f85e5") to Bridge.CREATOR_VERIFICATION,
        ("57d35dc3626f51a3f1b539eba1f33dbd8cf38d4e" to "6a7920f382228a041750761677053c173668ea21") to Bridge.CREATOR_VERIFICATION,
        ("6eb7105296b13d9447eb70514394bb7bd5bfb912" to "dd27630d2b7915ad0812ef68753b36a17197b1b3") to Bridge.CREATOR_VERIFICATION,
        ("da0d6fc468b63daa11ac1cdb2d40e86c923a19df" to "3db36a96e9eb871a55f97c7b192469f9f428ad2b") to Bridge.CREATOR_VERIFICATION,
        ("2a0d31c26369ee1a07bc177b8793412ce8a95131" to "f9969968baca61c0027ddaec296e57b3989170fd") to Bridge.CREATOR_VERIFICATION,
        ("cfa4eb09bfd208f48c98c734df5375cba2b8e77a" to "f89ba8d5eda188a72822f5fe1c8af1aa869cb3e6") to Bridge.CREATOR_VERIFICATION,
        ("0b89b2e6ddc26e43b1c802e4f3ac688908e66ea1" to "2bc6f1a266fb5484ee55637ea032abf5789ed5ff") to Bridge.CREATOR_VERIFICATION,
        ("491adce15c484594c7fa43a2c8c2ec5fa2f22343" to "39a3f9e3a12c53c22b70f5aca1bc8e17eb53700b") to Bridge.CREATOR_VERIFICATION,
        ("210ddc432c2cdf2fc7096ad24732ab364aa6d1a6" to "9a4096403522f32d743ac20a2374979927da7942") to Bridge.CREATOR_VERIFICATION,
        ("df0a6111813fd1797893deeade6b97501b139f11" to "55b06a11e15bc0b4dce28214157c76637fb69fb3") to Bridge.CREATOR_VERIFICATION,
        ("4be2fbf807217a283aa76dd8675e82ae504e48de" to "ef1f164835db4777670e15b8dfa07adca5c3d013") to Bridge.CREATOR_VERIFICATION,
        ("d65945087ed6c49f29445e600fe3eb2176d02adf" to "96bddaad9bc85c72c59a6a72894440f4c8b8042a") to Bridge.CREATOR_VERIFICATION,
        ("bacbf2d132f321b0aa53b41fb460b0e4e63adfa8" to "838512489efb1e47441a25acfdc8061a20d616a9") to Bridge.CREATOR_VERIFICATION,
        ("ceecea870f4029678a8bb0feef6055912dcb419c" to "c5802ec58c6b838dafa08df77ff82fce4969880d") to Bridge.CREATOR_VERIFICATION,
        ("85ab21eff86e6bcfb8cb8ea6ada6c030e191d125" to "b15fe204e5cdf7b46408aac2c32cfc69316777a1") to Bridge.CREATOR_VERIFICATION,
        ("1b8a5ffbf7613f0acceb4879760d30059311e38e" to "f8d8bb946b928f4a5b445bc5c26e5e6967df3b15") to Bridge.CREATOR_VERIFICATION,
        ("3931a1bd34d0e167a85d1ba4e1594ae689e631af" to "1f30f2ac4d6618647784aff48d5a71d9e7d4935f") to Bridge.CREATOR_VERIFICATION,
        ("e77debf1e943d535b1e52caa221e1449d2b51f8a" to "22c7943d5c89b6396108963639ca4304d7d16f74") to Bridge.CREATOR_VERIFICATION,
        ("ea3cb9c5257ef6df8653c2dab09140078c22ea3b" to "9cdd688f67e5d6789db5ed0496703a3eeadd0916") to Bridge.CREATOR_VERIFICATION,
        ("16ea4808d9110da1edeca6350f21138287db728e" to "f8c58a0d7a3666174e4db54571ebbc987a349526") to Bridge.CREATOR_VERIFICATION,
        ("b517b7bcefc1e427ed5c1dd099a4625d7b58ee4a" to "03b2a37acf515deb4fe53b29ba23863691c7ffc0") to Bridge.CREATOR_VERIFICATION,
        ("2b64b48bfd6144812721883ef1a13faac2f471aa" to "0ce2258284698af1b2d7cccd9f390f394a56779b") to Bridge.CREATOR_VERIFICATION,
        ("e44d5e042be07220213c175f39f1ffed65114c8f" to "b9b74cfa1d992395f4c3ccbc6e61f50aed3284a3") to Bridge.CREATOR_VERIFICATION,
        ("551cd211d7b6f1332bb63ddcf50e764b8aa60666" to "2a77915e67d4e89ec7138f8c718ad88127fcdf50") to Bridge.CREATOR_VERIFICATION,
        ("d4abc7e6507201146770d209e69233f5cf25e073" to "9a5e286b82944c27872ed3215330dd18b961af7f") to Bridge.CREATOR_VERIFICATION,
        ("45fcc0ef8361f97140b5eaa678ed09728094cf1e" to "fa50152be13795f5b7e7e5d283a76b14569b68e9") to Bridge.CREATOR_VERIFICATION,
        ("8c7afa52b5afa0d6ac8c36999e90cbe4f1c93dca" to "62fed383eb7463979a19541f2cba96984b6530fd") to Bridge.CREATOR_VERIFICATION,
        ("f0b1558fc88ad0b709a143e10563bb1ab1dca157" to "b6ddfeb6ce5bf161a8bd39d69d838dbde4bf6ca6") to Bridge.CREATOR_VERIFICATION,
        ("50a1a904f4a6fe617da859ea4c67cb06d1857e7c" to "796b3236ac5b7f82319102fbdb5fc856d47d0f35") to Bridge.CREATOR_VERIFICATION,
        ("6200ec6d54860fbeb15ac53a6a9e38d2de417f50" to "18a90719f8f1229266e1c5f9050bbe045600df52") to Bridge.CREATOR_VERIFICATION,
        ("932b452918a6bf4364b626cf98840e0be9895be6" to "7689664def7adc62147204240db355012635477e") to Bridge.CREATOR_VERIFICATION,
        ("ccdeae73b33bba76cd81324d1e55bc1d26fc43e1" to "84a26a6c22dbd997ac61ac4b68670a355bcf0a9e") to Bridge.CREATOR_VERIFICATION,
        ("632e778347c8ad9c535ed881b4ba4c5abbdc0023" to "7ad684bbc47e556aaa0c82595714198cd8da778d") to Bridge.CREATOR_VERIFICATION,
        ("6b65d36e9c854acc5c3911d28a8741178fae716c" to "4262131ef634a794214b0af2a3af0d30646a4f35") to Bridge.CREATOR_VERIFICATION,
        ("c8d9bc5e84d7a557373ac35f63d73f97db9bef63" to "3cd916d65d6b192307e09b3fc03e7c3c1c620822") to Bridge.CREATOR_VERIFICATION,
        ("9b8be0d23889e077bd0d395f6609f0083696b424" to "dab67a98f36e0aa52d2b77cd115a72d72fe16ad3") to Bridge.CREATOR_VERIFICATION,
        ("2f2bc88586bbc55e8bb162f778652edee38336aa" to "f507f1a331dc24c97ac5ed5f04711e17c44ce28e") to Bridge.CREATOR_VERIFICATION,
        ("357f8f2cfed40c6a8f96f9cb9954728cad7c067a" to "61a4a6852ed9ad6aacc0ec5ac24b6b597be7ba5b") to Bridge.CREATOR_VERIFICATION,
        ("243276b934471adb45b5c01124f8a20e9cb24a5c" to "8ba1103f9883b8c5aeda68698093d26a577baf7b") to Bridge.CREATOR_VERIFICATION,
        ("db5b62b3ef9843ffd2226519ee96a05106e35ed6" to "370267b171d868d0eb2b68461c5fe3dab1c71e85") to Bridge.CREATOR_VERIFICATION,
        ("29dfb2b4abc0d766b15a84071919c89ecd3d7100" to "ab3ac9455a352550651349565d8317dd58768ba2") to Bridge.CREATOR_VERIFICATION,
        ("aff6712d93bef4236896a78fb9f2c62c1e01f310" to "b47381a09984bf07759b524f28e4b37751aedd3c") to Bridge.CREATOR_VERIFICATION,
        ("52700b90f3585644ca8ae670f07efb332e85a544" to "72d1cf22507cd7db76b723dabf8b29672036f727") to Bridge.CREATOR_VERIFICATION,
        ("75c958ae2fd72f7db9d37b3529980ab35a07d3ea" to "daf05faff8935a8592762a1e90889866ae7112b2") to Bridge.CREATOR_VERIFICATION,
        ("216c0dbef0cb26934a895823d9e4967d2c356550" to "128273c672b6988f31d67ba1d1f9a69674d2fe70") to Bridge.CREATOR_VERIFICATION,
        ("5ce6cc6efc96dbbbc2a56b2f8fc6cf9b3c3f9b3d" to "3fb975f0003b6272b78549b41257359441870d46") to Bridge.CREATOR_VERIFICATION,
        ("36974258d971db72c5ac593e6fbbe8c8657187f1" to "b3446a8df8d2e8e1639f01b3118d27c49eb71d2c") to Bridge.CREATOR_VERIFICATION,
        ("f15e5cff0b2a5a499af89728e7b9e36ebd9fc1ea" to "5a540e1a72f525f46790c016f9e2c6b98acce325") to Bridge.CREATOR_VERIFICATION,
        ("ecc0f034f2a80d63a14bde82b98275600a0012bc" to "16b1c9d0119ff49b8b7c81af90876b781666321e") to Bridge.CREATOR_VERIFICATION,
        ("954454a971a184ce1c0baadb5a0b89bc62eec660" to "a431d663b01e8745b6f457fadd514a83db807d3f") to Bridge.CREATOR_VERIFICATION,
        ("346a3fdcf6007e6ceb968c71f03ca1fa3005ea4e" to "c6738904a94708bbd88c3faabae29face7143f39") to Bridge.CREATOR_VERIFICATION,
        ("c2c585cdca0c1177d292b51cff0824fe3fc03c68" to "b85eb8d0538404006dd74f04deb158a36350a80c") to Bridge.CREATOR_VERIFICATION,
        ("078e6daff8eb845ec3a6f49e689e576e8aa08f7b" to "ab18b04d9493116c4121e373bf92095227ebedc0") to Bridge.CREATOR_VERIFICATION,
        ("c98d5a5d0796e4e84b7e35303b8889ee73c2e59a" to "cdedd3c25472bff2dcb949fdb6b91bf826eee778") to Bridge.CREATOR_VERIFICATION,
        ("2d61c5e39dcedff7432d1b89ba09391c48487f62" to "937ef448103bd09afdf51208e296984299d9be2c") to Bridge.CREATOR_VERIFICATION,
        ("b14d5e1dd26806a7bc93d617957c3d313d6cec05" to "c8b0b31c8ec099ac2a4b59f8bb943aece6d2ccc4") to Bridge.CREATOR_VERIFICATION,
        ("13cb7848e35dac935d8c882cbaff2e90a557b02e" to "b9e2856a2efca33c57761745f22e2640c4c8183d") to Bridge.CREATOR_VERIFICATION,
        ("5564ae0437f5234729598e31e9a03a9b000b7adb" to "3a17ece267e75846861b07524a0f5166cace6737") to Bridge.CREATOR_VERIFICATION,
        ("0df2449cc800d2778d120799db5d1f380ee8beb5" to "32f15dbf3098a9d92baaff2e621ca49433e6e5fc") to Bridge.CREATOR_VERIFICATION,
        ("93c23294340952129046a4b587e72522375fb3a8" to "0ab1d6d4402b6e047d8c37f53bea96541f14b154") to Bridge.CREATOR_VERIFICATION,
        ("5a4a312ce59eb18893f416e058c033196983b9e4" to "749368892dc42d356c50d97904c5f20e7cd51486") to Bridge.CREATOR_VERIFICATION,
        ("3639a58fb24671c4ef623dac982cad3cd96721f6" to "ce829bb98c1b8eef208f4156d904aa08c6aed3af") to Bridge.CREATOR_VERIFICATION,
        ("caa0392c4ad6406e449398d2f35c113d501bbe4a" to "b09bd6dfaf2edcee81e5138a8a72b3da9ea53ae3") to Bridge.CREATOR_VERIFICATION,
        ("0b1f4c142e04b67a8410be6ac54d04691bd08f30" to "2e3b3f995faa016c951c08c51e9be9177ea745dc") to Bridge.CREATOR_VERIFICATION,
        ("3c4e2454d734b64d4d821179d6377e690cd505dd" to "54bc0a2213cdfe77d6b286a6315b44c65c21ae21") to Bridge.CREATOR_VERIFICATION,
        ("ee2c09aec1fa6ae05e17c5885bf9df15e723ec20" to "572d90a87ca37a83932b8d76ee82af6c9b9d45d0") to Bridge.CREATOR_VERIFICATION,
        ("38bf31cfd70a730a04d8095cc4508dfdbe8f07a3" to "1ea3db252994139e3e673adb652625bc003bc49b") to Bridge.CREATOR_VERIFICATION,
        ("ed4bb23a95f0128bdf78521554ec72b30284debd" to "1776ffe0db9e51a7e25d06cc5f3c96e542e9cb93") to Bridge.CREATOR_VERIFICATION,
        ("fa8f270bf3529bf2a0f3495a7560c789477386e2" to "e44309ffe58358e6bed4d900185f845086cb85b7") to Bridge.CREATOR_VERIFICATION,
        ("a4f13f6ae0637df9d50871e1b8e8f43a72e56c85" to "b64037d4345ece9f323ce5eec2af44fa3b418d40") to Bridge.CREATOR_VERIFICATION,
        ("75151af60992dd23abd7d2f2bea31406029fcfcb" to "54fd8592924123c9f99ffa6e16ab0cac7feaeed7") to Bridge.CREATOR_VERIFICATION,
        ("22d8d3715fa9ca0f719e7f86e406d6106c822d46" to "ca8e75e8d9135351fc3ce605da77bf9a98b28bdf") to Bridge.CREATOR_VERIFICATION,
        ("952c571c326a74c2b87195391bbaf144df8b18dd" to "0135f412666250d8a36f7fb9288a856eeb815b29") to Bridge.CREATOR_VERIFICATION,
        ("c3f7e71bb7ec88f60d1aa5fb0d9d66d75f9f7ebb" to "8957a227521db226587e8eaeb5c9674db97dbebc") to Bridge.CREATOR_VERIFICATION,
        ("bccf905cd07e1ac1b6a1aa9050d4956f6d1d0e0f" to "5555eea85ac3ba026e651b731ba31e92b8f8a66e") to Bridge.CREATOR_VERIFICATION,
        ("d8d5699904317c1bb11856c52a5eefcceeb9b845" to "05c60e01cba9c05375c6592f3c27f03a9b352dc4") to Bridge.CREATOR_VERIFICATION,
        ("2e63b4d007d121e3cda0669e3db233f61aa8fffd" to "cd4aaa378362b32b1102fb039025848249e7466d") to Bridge.CREATOR_VERIFICATION,
        ("f03eb587cc705bdfe8c19e592863bfdcb5496f44" to "379dc602f4c65ab625b3c2e94081bd5d2e2e592c") to Bridge.CREATOR_VERIFICATION,
        ("678275ab050b85f91108d6c09f15eb5e2f12b214" to "51868132e0a55da225b8f3be15d4c8070c21db69") to Bridge.CREATOR_VERIFICATION,
        ("ee0fd3ad001c9a197244f39f6402a34e03b5f68e" to "4f6bad3a15863b53be5d6f9133d90b325d4a4097") to Bridge.CREATOR_VERIFICATION,
        ("f511e5267636d6422c0570c764ff756e976c830e" to "67418583a4cbcb6b7ff5f4c471686ac87b3ee1cf") to Bridge.CREATOR_VERIFICATION,
        ("a60b1d298c1a0e2b2534cb9336f5c19141e87b88" to "b6af453e1c644119fbf661452f1f8698a08a3a18") to Bridge.CREATOR_VERIFICATION,
        ("5389fa399b0c653276f2480ce7fb06839d090454" to "c86788a98414dee6409e7d621dd4a5eb8a1c31d3") to Bridge.CREATOR_VERIFICATION,
        ("45eccf14e1fff2d00067cc38a6d1ce3ce1fb5bda" to "95d0102a5dbd01176884212dad7f41fd382d6ddf") to Bridge.CREATOR_VERIFICATION,
        ("46ff701e2bb49dbfc5fd8d4dc54d073ceeb5ec6f" to "5a45052df31c8f813b5508f830be793c1d56577f") to Bridge.CREATOR_VERIFICATION,
        ("40437fb808acee607e7e8305a0265ed21675a9af" to "ab2ec2e9a1109d6d0b8fa3b11962e0c062e0f08d") to Bridge.CREATOR_VERIFICATION,
        ("d6198575d194858c7214accc9e771ab5b18008ca" to "32c98dd12033115a46c1e0c73d5c2bf807952306") to Bridge.CREATOR_VERIFICATION,
        ("1837bf73bf74a025e7281e6133ce226262d853dc" to "5627e4b5117742fbfad4bed2acc483174b68e13b") to Bridge.CREATOR_VERIFICATION,
        ("64cb9a8f1f2222cd6a5e2a6fcef6dfce675aae54" to "62900ed6c4926231bd3e4e58b9d9fbf0e49812d5") to Bridge.CREATOR_VERIFICATION,
        ("af19eaa1f97a95afce86cce35669d4eff8c5574e" to "ff479fcf6f3c8c2214db2dc6cd597c976506c81c") to Bridge.CREATOR_VERIFICATION,
        ("013d6faa30b5d0b567e81c7f953630b97e697640" to "7bed7a3eafdbd15080897db7d07477c978b431a2") to Bridge.CREATOR_VERIFICATION,
        ("b4ae5065878cd1d6d98e0bf555bc45c688fedf92" to "63b3629e4e7411ef362ac7c143cf274268696454") to Bridge.CREATOR_VERIFICATION,
        ("b50b677ba1b6de085c0cf8ac07b8c5497b17e537" to "dbcf4e63202c9770125e65481c0a9e717c63f9bf") to Bridge.CREATOR_VERIFICATION,
        ("15440714083927d43b3c5aa9eedbb60d198dc9fe" to "8aab3cc6fce20dda3b36c9a73ae39e6e3a0c0797") to Bridge.CREATOR_VERIFICATION,
        ("f50e946277d785a90e18f9928a80f00543818062" to "aeb97c6caaf493e68ecdac33523f2f3ca9af8149") to Bridge.CREATOR_VERIFICATION,
        ("1b1bc80aaef70f090361bf777487633ce5cd329c" to "957ac73d06690d3ccc4216603e45945fb3dd8559") to Bridge.LEGACY,
        ("5d55f9d6ea209f86c79f02e1fb850a63b0b9e57f" to "2f927d18352254cc930af9dec2729ab6fcb3e7e1") to Bridge.COMPONENT,
        ("fc9c48111ad2250a236328895324066dec75eabe" to "02af4b9c6e5cfb15279409c94daf755737b7ce07") to Bridge.INSPECTION,
        ("cbcf3d475343b51b66a98a69fbadc7737a369359" to "ac0faddcc0a7a14f4ad97bbd455b51ab32d56bb2") to Bridge.PAIRED_LOWERING,
        ("ba039b4037f60803c65c69dd0629d32ed22ffdc5" to "5e2162f2b67ae5ee5c7cd97fc503c4a058cddfaa") to Bridge.PAIRED_VERIFICATION,
        ("0347c42cd54baaf6d149e16abf32fec521721899" to "ddd746f84c9e9010f475babc6421588eac86b0af") to Bridge.PAIRED_VERIFICATION,
        ("f84e78868413ad28c8f71c5fe09b9e133bab2826" to "1fded98c1834eb7bf7a0f43b3ff1e81762b7911c") to Bridge.CREATOR_VERIFICATION,
        ("201d97ae9390ed32b91c97dc020a343caed9d6ea" to "74049ebfce549c905de409d20568a22f306f94a4") to Bridge.CREATOR_VERIFICATION,
        ("db8f86f3cc4644daebb436ec04090273c6893c5c" to "52f30f22e79e732bb9b8ec1cc95f0926820facec") to Bridge.CREATOR_VERIFICATION,
        ("c24683cf11b21ca1d2e8079778ec48f402e91c1f" to "ba34186628acaba63c3815516dfc09764e3cbbed") to Bridge.CREATOR_VERIFICATION,
        ("abd73edb3ad0d64c1ab93c7961979b238d729347" to "32b11454d43dc155c982e9da0697bd39026d47fc") to Bridge.CREATOR_VERIFICATION,
        ("17733d027326dc080f24c9672abb1c5fb5b0c204" to "ec1d2087696149055d96d45b19f551dc0936b1fb") to Bridge.CREATOR_VERIFICATION,
        ("419bb40e8c0d05312d9803e91a3da1250eb4e379" to "a3296763898dbd732d81b9c03e43f562a5db8c20") to Bridge.CREATOR_VERIFICATION,
        ("941952697c1736a5488fde7bed0eb453eeb90afc" to "09a69fe16fb1b266a4d9f96889564df5bf8f203a") to Bridge.CREATOR_VERIFICATION,
        ("539a4f6b3c56effeab92d9289edea4d4bf47cf85" to "222db195a4f7c98807f2252ca8a01e9dfa2bf303") to Bridge.CREATOR_VERIFICATION,
        ("5e0fc3e5e1bbb817235a631108596a063833ef56" to "efefde768e62767cf8c905bc780d82e074bda30a") to Bridge.CREATOR_VERIFICATION,
        ("b9d644be15756b3302e458c81d0e37c43c4ba8e4" to "52ca4cc41e31cb03bf5d5a8dbe4099412ec9fcd2") to Bridge.CREATOR_VERIFICATION
    )
    private fun contract(commit: String, tree: String) = checkNotNull(reviewed[commit to tree]) {
        "Review the standalone bridge on this exact Files successor."
    }
    private fun runtime(name: String) = try {
        Class.forName("org.asterion.runtime.$name", false, javaClass.classLoader)
    } catch (_: ClassNotFoundException) { null }

    @Test fun unknownCommitOrMixedTreesCannotSelectAnyBridge() {
        for ((commit, tree) in reviewed.keys) {
            assertThrows(IllegalStateException::class.java) { contract("0".repeat(40), tree) }
            assertThrows(IllegalStateException::class.java) { contract(commit, reviewed.keys.first { it.second != tree }.second) }
        }
    }

    @Test fun exactPinControlsWhatTheActualHostOffers() {
        val spec = listOf(File(".."), File(".")).map { File(it, "spec/nexus-corpus-contract.v1.json") }
            .first { it.isFile }
        val consumer = JSONObject(spec.readText()).getJSONObject("reviewedConsumer")
        val vendored = consumer.optString("nativeSourceLayout") == "vendored-tree"
        val bridge = if(vendored) Bridge.CREATOR_VERIFICATION
            else contract(consumer.getString("nexusPinnedRuntime"), consumer.getString("nexusPinnedRuntimeTree"))
        val component = bridge != Bridge.LEGACY
        val creator = bridge == Bridge.CREATOR_VERIFICATION
        val verification = creator || bridge == Bridge.PAIRED_VERIFICATION
        val lowering = verification || bridge == Bridge.PAIRED_LOWERING
        val genesis = lowering || bridge == Bridge.INSPECTION
        val acquisition = runtime("InitialAcquisition")
        val pair = runtime("InitialResolverBinding")
        assertEquals(component, acquisition != null)
        assertEquals(component, NexusCreatorJobs.acquisitionAvailable())
        assertEquals(component, NexusCreatorCore.initialAcquisitionAvailable())
        assertEquals(component, NexusCreatorCore.continuationAvailable())
        assertEquals(genesis, NexusGenesisJobs.available())
        assertEquals(genesis, NexusCreatorTraining.fullWritingAvailable())
        assertEquals(genesis, pair != null)
        assertEquals(genesis, NexusGenesisJobs.pairAvailable(lowering = false))
        assertEquals(lowering, NexusGenesisJobs.pairAvailable(lowering = true))
        // Pre-verification pins cannot prepare Sound.
        assertEquals(verification, NexusGenesisJobs.pairPreparationAvailable())
        assertEquals(creator, NexusGenesisInput.creatorAvailable())
        val embedded=pair?.declaredMethods?.any{it.name=="lowerOperationalCreatorStored"}==true
        if(vendored||consumer.optString("nexusPinnedRuntime")=="d6c1a8a137ec8083833874dce36d94831122c11f")
            assertTrue("The phone runtime must include embedded Creator, not just historical issuance",embedded)
        assertEquals(embedded,NexusGenesisInput.operationalCreatorAvailable())
        val direct=acquisition?.declaredMethods?.singleOrNull{it.name=="initialDirectCreatorSchema"}
        if(vendored)assertNotNull("The current runtime must declare standalone Creator lowering",direct)
        direct?.let{
            assertEquals(Modifier.PUBLIC or Modifier.STATIC,it.modifiers)
            assertEquals(String::class.java,it.returnType)
            assertEquals("asterion.initial-owned-direct-creator/1",it.invoke(null))
        }
        assertEquals(genesis&&direct!=null,NexusGenesisInput.directCreatorAvailable())
        assertEquals(direct!=null&&NexusCreatorTraining.fullAvailable(),NexusCreatorTraining.fullAvailable("E09"))
        if (!component) return
        val bytes = ByteArray::class.java
        val long = java.lang.Long.TYPE
        val output = OutputStream::class.java
        val key = PublicKey::class.java
        val nativeFlags = Modifier.PRIVATE or Modifier.STATIC or Modifier.NATIVE
        val publicFlags = Modifier.PUBLIC or Modifier.STATIC
        fun method(owner: Class<*>, name: String, flags: Int, vararg args: Class<*>) {
            val method = owner.declaredMethods.single { it.name == name }
            assertEquals(name, flags, method.modifiers)
            assertEquals(name, bytes, method.returnType)
            assertEquals(name, args.toList(), method.parameterTypes.toList())
        }
        checkNotNull(acquisition)
        method(acquisition, "advance0", nativeFlags, bytes, bytes, bytes)
        method(acquisition, "stored0", nativeFlags, bytes, bytes, bytes, bytes, long, java.lang.Boolean.TYPE)
        method(acquisition, "sequence0", nativeFlags, bytes, bytes, bytes, bytes, long, bytes)
        val acquisitionMethods = acquisition.declaredMethods.map { it.name }
        assertEquals(creator, "initialImageProjectionSchema" in acquisitionMethods)
        if(creator)assertEquals("asterion.initial-owned-codec-flow/1",
            acquisition.getDeclaredMethod("initialImageProjectionSchema").invoke(null))
        for (name in listOf("inspectFirstStored", "lowerFirstStored", "verifyFirstStored", "genesis0"))
            assertEquals(name, genesis, name in acquisitionMethods)
        if (!genesis) return
        method(acquisition, "genesis0", nativeFlags, bytes, bytes, bytes, bytes, long, bytes,
            long, long, bytes, output, Array<ByteArray>::class.java)
        val journal = arrayOf(bytes, bytes, bytes, bytes, key, File::class.java, long)
        checkNotNull(pair)
        method(pair, "inspectPairedStored", publicFlags, *journal, *journal, bytes, bytes, key)
        for (name in listOf("lowerPairedStored", "lower0"))
            assertEquals(name, lowering, pair.declaredMethods.any { it.name == name })
        method(acquisition, "checked", if (lowering) Modifier.STATIC else Modifier.STATIC or Modifier.PRIVATE,
            bytes, bytes, Integer.TYPE, key)
        for (name in listOf("verifyPairedStored", "verify0"))
            assertEquals(name, verification, pair.declaredMethods.any { it.name == name })
        if (!lowering) return
        method(pair, "lowerPairedStored", publicFlags, *journal, *journal, bytes, bytes, key, output)
        if(embedded)method(pair,"lowerOperationalCreatorStored",publicFlags,*journal,*journal,bytes,bytes,key,output)
        method(pair, "lower0", nativeFlags, bytes, bytes, bytes, long, bytes, bytes, bytes, long, bytes, bytes, bytes, output)
        for (name in listOf("lowerCreatorStored", "verifyCreatorStored", "creator0"))
            assertEquals(name, creator, pair.declaredMethods.any { it.name == name })
        if (creator) {
            val prefix = arrayOf(*journal, *journal, bytes, bytes, key, bytes, bytes, bytes, key)
            method(pair, "lowerCreatorStored", publicFlags, *prefix, output)
            method(pair, "verifyCreatorStored", publicFlags, *prefix, bytes, bytes, bytes, bytes)
            method(pair, "creator0", nativeFlags, bytes, bytes, bytes, long, bytes, bytes, bytes, long,
                bytes, bytes, bytes, output, bytes, bytes, Array<ByteArray>::class.java)
        }
        if (!verification) return
        method(pair, "verifyPairedStored", publicFlags, *journal, *journal, bytes, bytes, key, bytes, bytes, bytes, bytes)
        method(pair, "verify0", nativeFlags, bytes, bytes, bytes, long, bytes, bytes, bytes, long, bytes, bytes, bytes, bytes, bytes)
    }
}
