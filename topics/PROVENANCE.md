# Topics engine provenance

`topics.py` and `test_topics.py` are byte-for-byte copies from the user-owned `codex-tracked` repository at commit `e231b2727e7afad96e1d535fc95cedf6358fc7f6`. The upstream checkout is at `/home/a/js/codex-tracked`. No separate license file was present at that commit.

| Upstream path | SHA-256 |
| --- | --- |
| `remote-threads/topics/topics.py` | `d8adb7a4ac1bf39d5e036785167b7d7374d8322c68924084d97031537dada871` |
| `remote-threads/topics/test_topics.py` | `dab61cd0b7a8f4031ef7fd87e5c9eda761f8e26bc8c2c014a22ca3cfa5044513` |

Run the original suite from the Control worktree root.

```sh
python3 -B -m unittest discover -s topics -p 'test_*.py' -v
```

Each test opens a database in its own temporary directory. The engine also accepts an explicit database path and actor. Application callers supply their private database path and authenticated actor when creating and dispatching a `Topics` instance, and close that instance on the same thread.
