# Third-party notices

The combined application is distributed under GPL-3.0-only. Its full license
is retained in `LICENSE`. Imported LXstats statistical/database portions
retain their MIT notice in `LICENSE-LXSTATS`.

## Background runtime source attribution

Adapted background runtime portions originate from GKD:
https://github.com/gkd-kit/gkd (GPL-3.0-only).

Affected portions include privilege recovery and owner-death lifecycle,
transparent overlay coordination, crash restart limiting and the Shizuku
external startup bridge/AIDL. They have been modified, renamed under
`com.lxstats.runtime`, and integrated with listening statistics. Unrelated
screen matching, subscriptions, gestures and screenshot implementations
are not included. This notice preserves source provenance and license
attribution; it is not application branding or an affiliation claim.

## Runtime and build dependencies

- Priv Kit — https://github.com/priv-kit/priv-kit — Apache-2.0
- Shizuku API — https://github.com/RikkaApps/Shizuku-API — MIT
- Kotlin / kotlinx.coroutines / atomicfu — Apache-2.0
- AndroidX / Compose — Apache-2.0
- Gradle — Apache-2.0
- JUnit — EPL-1.0, test dependency
- Robolectric — MIT, test dependency

Third-party dependency names, namespaces and notices are not removed or
misrepresented as project-owned code. Downstream binary distributors must
also preserve the license notices supplied by their resolved dependencies.
