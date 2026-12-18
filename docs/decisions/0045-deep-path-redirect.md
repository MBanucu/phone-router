---
title: Deep-path redirect (T1.5.4)
description: "GET /<service>/<rest> maps to <endpoint>/<rest>, query kept; trailing slash kept; unknown 404, non-GET 405."
status: accepted
date: 2026-12-18
tags: [resolution, http]
type: decision
---

# Deep-path redirect (T1.5.4)

`RedirectRoutes` takes the first path segment as the service and appends the remaining path to the endpoint `Location` (`/herdr/docs/guide` → `https://one.example/docs/guide`), keeping the query string. `/herdr/` keeps the trailing slash. Internal `/_` paths and blank first segments are not handled. Unknown service, deep or not, returns 404; non-GET still returns 405 with `Allow: GET`. Audit and rate-limit behavior are unchanged.
