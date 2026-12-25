# Notes for agents

PhotoCleaner is a non-commercial app for private use. It has one user and runs mainly on a
Samsung Galaxy S26 Ultra, on photos and videos in the phone's own storage.

This holds for writing code and for reviewing it:

- **Work for that phone.** Do not add code for unusual devices, old Android versions, cloud
  storage providers or other cases this user is not going to meet. `minSdk` is 26, but nothing
  below the Android version of that phone needs special care.
- **Keep a change as small as the request.** Prefer the variant that rules a case out over code
  that handles it. When a change is about to grow far beyond the request, say so first.
- **In a review, report what can really happen on that phone.** Give the steps that lead to it and
  how likely they are. Leave out theoretical cases, or list them in one line as not worth fixing.
- **The photos still matter.** Losing or damaging a file, or writing to the wrong one, is worth
  preventing whenever ordinary use can lead to it, and that includes the app being closed in the
  middle of a write.
- Existing code that already handles rare cases stays as it is unless there is a reason to touch it.

Code, comments, texts on screen, documentation and commit messages are in English.
