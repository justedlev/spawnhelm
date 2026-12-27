# 1. Keep the HTTP client of Java

- **Status:** accepted
- **Date:** 2026-12-27
- **Issue:** [#226](https://github.com/justedlev/spawnkeeper/issues/226)

## Context

All requests to other services go through `Downloader`. It uses `java.net.http.HttpClient` and reads the content with a
small `Flow.Subscriber` and a queue of its own, because the client has no time limit for a single read. The question was
whether [Apache HttpClient 5](https://hc.apache.org/httpcomponents-client-5.7.x/) could replace this code without losing
any of the following:

- A download stops when no data arrives for some time, but its total time is not limited.
- Interrupting the thread stops it at once, closes the connection, and deletes the temporary file.
- A file gets its final name only after it is complete and checked.
- Short answers have a size limit, and a slow disk slows the server down instead of filling the memory.
- A request is not repeated after 429 or 503, HTTPS is never left for HTTP, and certificates are checked.

## Options

1. Keep `java.net.http`.
2. Use the classic, blocking API of Apache HttpClient 5.7 with HttpCore 5.5.1.

## Results

A prototype of the second option had the same methods as `Downloader`. Both ran on Linux with Oracle JDK 25.0.5.1
against the same local server, with a stall timeout of 0.5 or 20 seconds. The connect timeout of the prototype was 0.5
seconds instead of 15, to keep the tests short. It also passed all cases of `DownloaderTest`, and is not in the
repository.

| Case | Java | Apache, configured to match |
|---|---|---|
| Complete file, progress, slow file that takes longer than the stall timeout | Works | Works |
| Stall in the TLS handshake, before the headers, or in the content | Timeout, connection closed | Same |
| TCP connection never answered | Timeout | Same |
| Interrupt while connecting, in the TLS handshake, before the headers, or in the content | Ends after 0–1 ms, connection closed | Same, but only with another thread |
| Refused, closed without an answer, incomplete with a length or in chunks | Connection error | Same |
| 404, 429, 503 | Status error, 1 request | Same, but 2 requests for 429 and 503 by default |
| Redirect, endless redirect | Followed, status 302 after 5 requests | Same with own code |
| Redirect from HTTPS to HTTP | Refused | Same with own code, but followed by default |
| Untrusted certificate | `SSLHandshakeException` | Same |
| Answer over 32 MiB, failure while writing | Error, connection closed | Same, but only after canceling the request |
| 64 MiB with a blocked receiver | 2 MiB sent ahead | Same |
| Headers that arrive slowly, for longer than the stall timeout in total | Timeout | Works, because the limit is for every read |
| Service closes a kept connection | 0 of 20 requests fail | 0 of 20, but 10 of 20 without another setting |
| First of two addresses of a host refuses | Connection error | Works with the second address |
| 10 requests in a row, 8 at the same time | 1 connection, works | Same, but 5 connections per host by default |
| Proxy from `http.proxyHost` | Used | Used |
| Temporary files left after a failure | None | None |
| Threads left | 1 selector and its idle workers | None |

What Apache HttpClient needs to behave like this:

- **Interrupts.** They do not stop a blocking read: a request on a normal thread still ran 4 seconds after its interrupt.
  The prototype therefore ran each transfer on a virtual thread, while the caller waited, canceled the request if it was
  interrupted, and waited for the other thread to end. The code that receives the data then also runs on that thread, so
  it does not have the `LogScope` of the caller.
- **Closing.** Closing an answer early reads the rest of it first: 1.9 seconds for 20 slow bytes. The request must be
  canceled before that.
- **Defaults.** Repeated requests, decompression, which hides the size, cookies, redirects to HTTP, the limits for
  connections, and the check of kept connections had to be changed. A later version can add more of these.

| | Java | Apache |
|---|---|---|
| Lines of `Downloader`, without comments and blank lines | 232 | 251 |
| The same without imports | 202 | 206 |
| New libraries | None | 3 jar files, 2,457,589 bytes: `httpclient5`, `httpcore5`, and `httpcore5-h2` |
| HTTP/2 | Yes, from its documentation | Not in the classic API |

The new files would add 7.6% to the 32.2 MB of libraries in the packages. SLF4J, their only other required dependency, is
already there. The Java runtime would not get smaller: it also starts the servers, so it contains `java.se`, which
includes `java.net.http`. The library runs on JDK 25 without warnings. Its license is the Apache License 2.0, and each
file contains its license and notices, so `NOTICE` and `ThirdParty` would need an entry, but `licenses` no new file.

## Decision

Keep `java.net.http`. The library removes the subscriber and the queue, but needs a second thread, cancellation, and a
redirect rule instead, so the code does not get smaller or simpler. Its defaults differ from the required behavior in
several places, and mistakes there are easy to miss. In return, it only adds the attempt with a second address.

## Consequences

- `Downloader` keeps its own code for the stall timeout. `DownloaderTest` describes the behavior that any replacement
  must keep.
- `Downloader` only tries the first address of a host.

## When to decide again

- Users report downloads that fail because one address of a service does not work.
- `java.net.http` gets a time limit for a single read, which would make the subscriber unnecessary.
- Spawnkeeper needs something that `java.net.http` does not have, or a new Java version breaks the current behavior.

## Not checked

Windows, real services, HTTP/2, proxies with a password, and slow name servers.
