# RDF Messages Tests, copied

These files are the tests of the W3C RSP Community Group's
[RDF Messages Tests](https://w3c-cg.github.io/rsp/spec/messages-tests) (Living Document, 15 December 2026).
The editors waived copyright under CC0 and also offer the document under the Open Web Foundation
Agreement 1.0.

Each `<pre>` block was copied byte for byte by a script, not retyped. The copies were made from the
22 October 2026 version, a single page. The 15 December version splits that page by format; every file
was checked against the new pages, which hold the same blocks and no others. The file names keep the
old page's section numbers:

| Files | Where the tests are now |
|---|---|
| `1.1.*` | [Turtle family tests](https://w3c-cg.github.io/rsp/spec/serializations/turtle-tests), *Parsing Tests* |
| `1.2.*` | [NDJSON-LD tests](https://w3c-cg.github.io/rsp/spec/serializations/ndjson-ld-tests) |
| `1.3.*` | [RDF/XML tests](https://w3c-cg.github.io/rsp/spec/serializations/rdf-xml-tests), *Parsing Tests* |
| `1.4-*` | Turtle family tests, *Serialization Tests* |
| `1.5.1` to `1.5.3` | Turtle family tests, *Error Tests* |
| `1.5.4` to `1.5.7` | RDF/XML tests, *Error Tests* |

What each file is:

- `<id>.txt`, `<id>.ndjson` or `<id>.rdf`: a test's input;
- `<id>.expected`: the expected result as the page states it;
- `1.4-<n>.input` and `1.4-<n>.expected`: the two round trips;
- `INDEX.tsv`: each test's id and title.

`RdfMessagesTestSuiteTest` reads these files. Where an expectation is a list of N-Quads lines, the
test parses that list. Where it is prose ("the two blank nodes must not be the same RDF term"),
the test encodes the check by hand.
