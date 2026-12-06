---
description: Developer fixes the issues in docs/REVIEW-ISSUES.md
agent: developer
---

Fix the review issues: read `docs/REVIEW-ISSUES.md` and fix every issue in the code according to your "Fix review issues" procedure. Do not touch unit tests or anything in `docs/`, except for one
thing:
after handling each issue, insert a "Developer comment" (fixed / not fixed / disputed, and how) right after that issue's entry in `docs/REVIEW-ISSUES.md`. Only insert; never change or delete any
existing text of that file. Stage every file you newly create with `git add <path>` (explicit paths only); do not commit. If the file does
not exist, say there is nothing to fix. Report the status of each issue ID.
