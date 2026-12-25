# Releasing

Every finished change goes out as a **beta** first, as soon as its tests pass. A **stable** release
is a separate decision by the owner, once the beta has been used on a real phone.

| | Beta | Stable |
|---|---|---|
| Tag | `beta-0.3.6-1`, `beta-0.3.6-2`, … | `v0.3.6` |
| Name in the app | 0.3.6 beta 1 | 0.3.6 |
| Who is offered it | people with Settings → Updates → *Beta updates* on | everybody |
| GitHub | pre-release | latest release; the site, the QR code and `releases/latest/download/CUEd.apk` point at it |

Run the *Release* workflow from the branch to publish, with the tag as its input, or push the tag.
The notes come from that version's section in `CHANGELOG.md`; betas of 0.3.6 use the `## 0.3.6`
section, so keep adding to it until 0.3.6 is stable.

## Why beta tags start with `beta-`

CUEd up to 0.3.5 ignores GitHub's pre-release mark and reads a version as the digits before the
first `-`. A tag like `v0.3.6-beta.1` would reach every one of those phones as "0.3.6 is available".
They read `beta-0.3.6-1` as version 0 and leave it alone. `UpdateChannelTest` keeps that in place.

Those apps also look at the ten newest releases only. If more than ten betas follow a stable
release, someone still on 0.3.5 or older is not told about that stable one until the next.

## Moving between them

A beta installs over the stable app and keeps the library, playlists and play counts: same app id,
same signing key, higher build number. The stable version it leads up to installs over it the same
way. Going back to an *older* stable version is not possible without uninstalling, because Android
refuses downgrades; the app says so before a beta is downloaded.
