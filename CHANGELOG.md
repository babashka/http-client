# Changelog

Babashka [http-client](https://github.com/babashka/http-client): HTTP client for Clojure and babashka built on java.net.http

## Unreleased

- Document the `:decompress-body` option

## 0.4.27 (2026-12-14)

- [#95](https://github.com/babashka/http-client/issues/95): don't send `Content-Length: 0` for a GET or DELETE without a body ([@klapuch](https://github.com/klapuch))
- [#96](https://github.com/babashka/http-client/issues/96): return an empty body for a response without content that has a `Content-Encoding: gzip` or `deflate` header ([@klapuch](https://github.com/klapuch))
- [#97](https://github.com/babashka/http-client/issues/97): close the response body when gzip or deflate decompression fails ([@klapuch](https://github.com/klapuch))

## 0.4.26 (2026-10-25)

- [#91](https://github.com/babashka/http-client/issues/91): `decode-body` passes a nil body through, e.g. of a 407 to `CONNECT`

## 0.4.25 (2026-09-11)

- [#86](https://github.com/babashka/http-client/issues/86): `uri-with-query` no longer decodes the existing query, fragment and user info when `:query-params` are used ([@dylanpulver](https://github.com/dylanpulver))

## 0.4.24 (2026-07-26)

- [#80](https://github.com/babashka/http-client/issues/80): accept a function of the request URI in `:proxy` to select a proxy per request ([@jeeger](https://github.com/jeeger))

## 0.4.23 (2025-06-06)

- [#75](https://github.com/babashka/http-client/issues/75): override existing content type header in multipart request
- Accept `:request-method` in addition to `:request` to align more with other clients
- Accept `:url` in addition to `:uri` to align more with other clients

## 0.4.22 (2024-11-11)

- [#73](https://github.com/babashka/http-client/issues/71): Allow implicit ports when specifying the URL as a map ([@lvh](https://github.com/lvh))
- [#71](https://github.com/babashka/http-client/issues/71): Link back to sources in release artifact
([@lread](https://github.com/lread))

## 0.4.21 (2024-09-10)

- [#68](https://github.com/babashka/http-client/issues/68) Fix accidental URI path decoding in uri-with-query ([@hxtmdev](https://github.com/hxtmdev))

## 0.4.20 (2024-08-13)

- [#60](https://github.com/babashka/http-client/issues/60): Minimum Clojure version is now 1.10 instead of 1.11
([@lread](https://github.com/lread))

## 0.4.19 (2024-04-24)

- [#55](https://github.com/babashka/http-client/issues/55): allow `:body` be `java.net.http.HttpRequest$BodyPublisher`

## 0.4.18 (2024-04-18)

- Support a Clojure function as `:client` option, mostly useful for testing

## 0.4.17 (2024-04-12)

- [#49](https://github.com/babashka/http-client/issues/49): add `::oauth-token` interceptor
- [#52](https://github.com/babashka/http-client/issues/52): document `:throw` option

## 0.4.16 (2024-02-10)

- [#45](https://github.com/babashka/http-client/issues/45): query param values are double encoded

## 0.4.15 (2023-09-04)

- [#43](https://github.com/babashka/http-client/issues/43): when using a string key for `Accept` header, the value is overridden by the default

## 0.4.14 (2023-08-17)

- [#41](https://github.com/babashka/http-client/issues/41): add `:uri` to response map

## 0.4.13 (2023-08-08)

- [#38](https://github.com/babashka/http-client/issues/38): Fix double wrapping of futures on exceptions during async requests ([@axvr](https://github.com/axvr))

## 0.4.12

- Add `babashka.http-client.websocket` API (mostly based on hato, thanks [@gnarroway](https://github.com/gnarroway)). See [API docs](https://github.com/babashka/http-client/blob/main/API.md#babashka.http-client.websocket).
- The `:ssl-context {:insecure true}` option was made more accepting, see babashka issue [#1587](https://github.com/babashka/babashka/issues/1587)
- [#32](https://github.com/babashka/http-client/issues/32): Documentation updates for missing parameters and functions ([@casselc](https://github.com/casselc))
- [#34](https://github.com/babashka/http-client/issues/34): add construction helpers for `:cookie-handler`, `:ssl-parameters`, and `:executor` ([@casselc](https://github.com/casselc))

## 0.3.11

- Fix [#28](https://github.com/babashka/http-client/issues/28): add `:authenticator` option

## 0.2.9

- Accept `java.net.URI` as uri directly in `request`, `get`, etc.
- [#22](https://github.com/babashka/http-client/issues/22): Support options for `:ssl-context`, similar to hato
- [#23](https://github.com/babashka/http-client/issues/23): ease construction of `ProxySelector` via `:proxy` key

## 0.1.8

- Fix binary file uploads

## 0.1.7

- Add `:async-then` and `:async-catch` callbacks that go together with `:async`
- Change `:follow-redirects` option from `:always` to the safer `:normal`

## 0.1.6

- Merge client `:request` options earlier to pick up on `:interceptors` settings

## 0.1.5

- Add `http/put` convenience function

## 0.1.4

- Implement `:multipart` uploads, largely based on [hato](https://github.com/gnarroway/hato)'s implementation
- [#13](https://github.com/babashka/http-client/issues/13): Add a default user-agent header: `babashka.http-client/<released-version>` ([@lispyclouds](https://github.com/lispyclouds))

## 0.0.3

- [#12](https://github.com/babashka/http-client/issues/12): Do not uncompress (empty) body of `:head` request

## 0.0.2

- Introduce `:request` option in `client` function for passing default request options via client.
- Expose `default-client-opts`, a map which can be used to get same behavior as (implicit) default client
- Accept `gzip` and `deflate` as encoding in default client
- Set accept header to `*/*` in default client

## 0.0.1

Initial version
