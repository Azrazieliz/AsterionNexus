# Asterion Files source ownership

The complete Files source is tracked directly under `vendor/asterion-format/` in Nexus, not a Git submodule. The initial import was Azrazieliz/.asterion commit `879e395ecad4913d763a0c180c735c4b5676b1a1`, tree `be60d6ca24a17cbcc79d7309b2c24e3198eddda7`, before the monorepo build adjustments. The former repository and history remain intact.

Develop Files and Nexus together in this repository. A clean committed subtree (`git rev-parse HEAD:vendor/asterion-format`) is the native build identity and the source tree in the runtime receipt. It is not a separate commit to update. App-only source changes can reuse an independently admitted native build with the same Files tree; source changes require a newly qualified runtime. A modified working or staged Files tree cannot be admitted as committed source. Existing historical standalone/submodule receipts are not silently accepted as a current monorepo build.

There is no change to the .asterion file format, application signing identity, existing user files, or runtime acceptance requirements.
