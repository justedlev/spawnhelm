# Keep the JDK HTTP client for downloads

Recommendation for [#226](https://github.com/justedlev/spawnhelm/issues/226), based on develop at `9c8d02d`.

Keep the shared JDK client and its bounded subscriber. Apache HttpClient 5 Classic can stream the same files, but
preserving cancellation and redirect behavior required enough extra code to offset removing the subscriber.

## What changed in the experiment

An isolated build used HttpClient 5.7 with a 15-second connect timeout and socket and response timeouts set to
the download stall interval. It read the entity stream in chunks with automatic retries, redirects, cookies and
decompression disabled. A bounded redirect loop rejected HTTPS downgrades. The JDK client uses
`Redirect.NORMAL`, a 15-second connect timeout, a timed wait for headers and a timed queue poll for each body part.
The production stall interval is 30 seconds.

With the default Classic client on a platform thread, an interrupted read was still blocked after one second
waiting for the second byte of a two-byte response. Calling `request.cancel()` released the reader and the server
observed the disconnect. The prototype therefore ran the transfer on a virtual thread, tracked the active request
across redirects, cancelled it on caller interruption and waited for the worker to exit. It also aborted on sink
failure to avoid draining a potentially endless entity.

## Evidence

On Linux with JDK 25, both implementations passed the same 111 cases in the selected suites. These include 24
`DownloaderTest` cases using `FakeService` and loopback sockets.

- A transfer delivering data every 250 ms outlasted a two-second stall interval. A 500 ms interval stopped stalled
  TLS handshakes, headers and bodies. Caller interruption also stopped each phase. The fixture checks connection
  refusal separately. A silent TCP connect timeout was configured but not measured.
- Truncated fixed-length and chunked bodies failed. Responses with status 404, 429 and 503 produced one request
  each. Relative redirects worked, loops stopped, untrusted certificates failed and a trusted HTTPS endpoint
  could not redirect to HTTP. Only a child JVM trusted the temporary certificate.
- A slow consumer limited read-ahead. The 32 MiB in-memory limit and a failing receiver both stopped the sender.
  Tests checked progress with and without a known size, checksum rejection before publication and file cleanup.

Keep source URL restrictions in the catalogs and preserve the application's user agent, localized errors,
verification callbacks and temporary file handling. Redirect tests cover scheme changes and loops only.
Neither client provides a catalog-specific host allowlist on each hop. The prototype created a client per transfer.
Shared pool shutdown, proxy behavior, POST redirects and Windows installers remain unverified.

## Limit: only the first address of a service

Checked for [#252](https://github.com/justedlev/spawnhelm/issues/252) with JDK 25.0.5. If the name of a service has
several addresses and the first one refuses the connection, the download fails, although another address may work. The
client creates `new InetSocketAddress(host, port)`, which contains only the first address. After a refused connection
it tries once more, but with the same name and normally the same address. The API has no setting for this.

To reproduce it, map a name to `127.0.0.2` and then to `127.0.0.1` in a file for `-Djdk.net.hosts.file`, and let a
server listen only on `127.0.0.1`. The request ends with a `ConnectException`.

The limit stays, because no way around it is both simple and safe:

- **The address in the URI.** The client then checks the certificate against the address instead of the name. It also
  refuses to set the `Host` header, unless a system property allows this for all clients in the application.
- **An `InetAddressResolverProvider`** could return the addresses in another order, but it applies to every lookup in
  the application, and it does not know which address has failed.
- **A `ProxySelector`** belongs to one client, but it can only choose a proxy. For `https`, the client asks it for a
  tunnel with `CONNECT` and still checks the name. This would need our own local proxy, which tries the addresses,
  copies the data in both directions, and respects the proxy settings of the system. It was not built, because it is
  much more code than the problem justifies.
- **Another client only for this case** would need its own handling of timeouts, interrupts, and redirects, which is
  what this decision avoids.

No user has reported this problem. Revisit it if someone does, or if the JDK client starts to try all addresses.

## Connections lost in the TLS handshake

The JDK client reports these as an `SSLHandshakeException`, like a rejected certificate. `Downloader` tells them apart
by the cause: an `IOException` that is not an `SSLException` if the connection was reset or ended inside a TLS record,
and a `CertificateException` for a certificate. If the service closes the connection normally, the client creates the
exception without a cause. A handshake refused with a TLS alert has the same type and no cause either, so in this one
case `Downloader` compares the message. `DownloaderTest` covers each case.

## Cost and reproduction

Counting nonblank lines of `Downloader.java` excluding package, imports and comment lines gave 201 for the JDK
and 217 for the prototype (325 and 306 total lines respectively). Comparing packaged `target/lib` directories
showed three additional jars totaling 2,457,589 bytes before installer compression. HttpClient 5.7, HttpCore
5.5.1 and HttpCore H2 5.5.1 each include Apache 2.0 LICENSE and NOTICE files. A migration would need to retain
those notices and track updates. The installer already includes `java.se`, which includes `java.net.http`.

The JDK run included the selected suites in the following check. Interface tests ran separately in batches
to bound JavaFX memory use.

```sh
./mvnw -o -B verify '-Dtest=!InterfaceTest'
```

The isolated Apache build used the following commands. The first also runs the comparison suites on this branch.
The second used a prototype-only test for the blocking read described above.

```sh
./mvnw -o -B test '-Dtest=DownloaderTest,*CatalogTest,ServerModsTest,ClientSyncTest'
./mvnw -o -B package -Dtest=BlockingControlTest
```

Revisit this decision if a shared streaming implementation can pass these tests with simpler cancellation and
resource management. Any production migration belongs in a separate change.
