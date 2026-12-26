# Notes for agents

PhotoCleaner is a non-commercial app for private use. It has one user and runs mainly on a
Samsung Galaxy S26 Ultra, on photos and videos in the phone's own storage.

This holds for writing code and for reviewing it:

- **Work for that phone.** Do not add code for unusual devices or other cases this user is not
  going to meet. `minSdk` is 36 (Android 16), so there are no older versions to think of.
- **Only files that are physically on the phone**, in folders of its own storage. No cloud
  storage providers, and no code for a file that is somewhere else or still loading. Folders are
  listed and files are read by their path, with the shared code in `files/`; the app does not start
  without access to all files and to photos and videos with their location.
- **No cache between scans.** A scan reads every file. Do not add a database or a file of
  remembered results.
- **One thing at a time.** The user finishes the work in one function before opening another, so
  changes never run at the same time and never wait for one another. Blocking operations are
  fine. Do not add queues, locks or handling for two functions that work at once.
- **The functions do not depend on each other.** A change in Timeline needs nothing from Geo or
  Duplicates, and the other way round. Shared code is for reading and writing files.
- **Keep a change as small as the request.** Prefer the variant that rules a case out over code
  that handles it. When a change is about to grow far beyond the request, say so first.
- **In a review, report what can really happen on that phone.** Give the steps that lead to it and
  how likely they are. Leave out theoretical cases, or list them in one line as not worth fixing.
- **The photos still matter.** Losing or damaging a file, or writing to the wrong one, is worth
  preventing whenever ordinary use can lead to it, and that includes the app being closed in the
  middle of a write.
- **Every change to a photo or a video goes through `files/SafeWriter`**: a changed copy takes the
  place of the file in one step. Never write into the user's file itself, and do not add
  journals or repairs at the start of the app.
- The app is being simplified step by step to match these rules. Code that still goes against
  them (a function that goes on working in the background once its screen is left, Timeline
  correcting the results of Duplicates after a rename) is going to be removed: do not extend it,
  and do not report in a review that it is still there.

Code, comments, texts on screen, documentation and commit messages are in English.
