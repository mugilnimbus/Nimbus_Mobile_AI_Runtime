# Contract examples

These files are API version 1, as the first 2.0 client and server wrote it. The tests of the server and of the SDK read the same files, so a change that breaks an older client or an older server fails a test.

| File | The server must | The SDK must |
|---|---|---|
| `v1/request-*.json` | Accept it | Write it |
| `v1/event*.json` | Write it | Understand it |

Never change a file of a released version. A new field or event gets a new file.
