import Foundation

precondition(ServerSettings.normalize("lab")?.absoluteString == "https://lab:9120")
precondition(ServerSettings.normalize("lab.ts.net")?.absoluteString == "https://lab.ts.net")
precondition(ServerSettings.normalize("http://lab:9120/")?.scheme == "http")
precondition(ServerSettings.normalize("ftp://lab") == nil)
precondition(ServerSettings.normalize("https://user:pass@lab") == nil)
let tool = ToolActivity(id: "id", name: "write_file", preview: "", done: true,
                        args: #"{"path":"./sample.MD","content":"one"}"#)
let first = ArtifactLogic.ingest(ArtifactState(), tools: [tool], cwd: "/work", now: 1, live: true).state
let again = ArtifactLogic.ingest(first, tools: [tool], cwd: "/work", now: 2, live: true).state
precondition(again == first && first.artifacts.first?.path == "/work/sample.MD")
precondition(first.artifacts.first?.versions.count == 1)
let html = ArtifactLogic.sandboxed("<!doctype html><script>test()</script>")
precondition(html.range(of: "connect-src 'none'")!.lowerBound < html.range(of: "<script>")!.lowerBound)
precondition(html.contains("form-action 'none'"))
