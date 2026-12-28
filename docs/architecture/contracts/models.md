# Models

**Owns:** The model catalog, the model files on the phone, their checksums and downloads, and the default model.
**Does not own:** Loading a model into memory.

## Public interface

| Function | Input | Output | Errors |
|---|---|---|---|
| `installed()`, `active()` | — | The installed models, the chosen default | — |
| `fileFor(model)`, `intact(model)`, `isDamaged(model)` | `InstalledModel` | The file, and whether it is the one that was installed | — |
| `activate(id)`, `delete(id)` | Model id | The new default, or whether it was removed | `IllegalArgumentException`, `IllegalStateException` |
| `startDownload(model)`, `pending()`, `finishDownload(state)`, `cancelDownload()` | `CatalogModel`, `DownloadState` | The state of the one download, or the installed model | `IllegalStateException`, `DownloadStillFinalizingException` |
| `import(name, input)` | File name and stream | The installed model | A failed `Result` |
| `InstalledModel.toJson()`, `installedModel(json)` | One model | The stored form of a model | `JSONException` |

## Rules

| # | Always true |
|---|---|
| 1 | The names of the stored form stay as in 1.x, so an update keeps the models. |
| 2 | The context limit of each model stands in the catalog, and nowhere else. |
| 3 | A model is listed only after its checksum or its signature was checked. |

## Data it owns

| Data | Where | Kept until |
|---|---|---|
| Model files | App files | The person removes the model |
| Model list, default model, download | Preferences | The model is removed |
