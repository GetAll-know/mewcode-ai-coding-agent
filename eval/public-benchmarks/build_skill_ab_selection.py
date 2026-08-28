import argparse
import hashlib
import json
from pathlib import Path


TRAIN_COUNTS = {
    "alibaba/fastjson2": 2,
    "fasterxml/jackson-core": 3,
    "fasterxml/jackson-databind": 4,
    "fasterxml/jackson-dataformat-xml": 1,
    "google/gson": 2,
}
TEST_COUNTS = {
    "alibaba/fastjson2": 3,
    "fasterxml/jackson-core": 7,
    "fasterxml/jackson-databind": 14,
    "fasterxml/jackson-dataformat-xml": 3,
    "google/gson": 3,
}
GUARDRAIL_COUNTS = {
    "apache/dubbo": 2,
    "googlecontainertools/jib": 3,
    "mockito/mockito": 5,
}
LICENSES = {
    "alibaba/fastjson2": "Apache-2.0",
    "apache/dubbo": "Apache-2.0",
    "fasterxml/jackson-core": "Apache-2.0",
    "fasterxml/jackson-databind": "Apache-2.0",
    "fasterxml/jackson-dataformat-xml": "Apache-2.0",
    "google/gson": "Apache-2.0",
    "googlecontainertools/jib": "Apache-2.0",
    "mockito/mockito": "MIT",
}


def digest(value: str | bytes) -> str:
    if isinstance(value, str):
        value = value.encode("utf-8")
    return hashlib.sha256(value).hexdigest()


def load_rows(source: Path) -> tuple[list[dict], list[dict]]:
    rows, sources = [], []
    for path in sorted(source.glob("*_dataset.jsonl")):
        raw = path.read_bytes()
        count = 0
        with path.open(encoding="utf-8") as stream:
            for line in stream:
                if line.strip():
                    row = json.loads(line)
                    row["_source_file"] = path.name
                    rows.append(row)
                    count += 1
        sources.append({"file": path.name, "sha256": digest(raw), "rows": count})
    return rows, sources


def repository(row: dict) -> str:
    return f"{row['org']}/{row['repo']}"


def select(rows: list[dict]) -> list[dict]:
    grouped: dict[str, list[dict]] = {}
    for row in rows:
        grouped.setdefault(repository(row), []).append(row)
    for values in grouped.values():
        values.sort(key=lambda row: (int(row["number"]), row["instance_id"]))

    selected: list[dict] = []
    for repo, train_count in TRAIN_COUNTS.items():
        values = grouped[repo]
        test_count = TEST_COUNTS[repo]
        if len(values) < train_count + test_count:
            raise SystemExit(f"not enough tasks for {repo}: {len(values)}")
        training = values[:train_count]
        # Select the latest test tasks, making the time split explicit and leaving a gap when possible.
        testing = values[-test_count:]
        if max(int(row["number"]) for row in training) >= min(int(row["number"]) for row in testing):
            raise SystemExit(f"time split overlap for {repo}")
        for row in training:
            selected.append(enrich(row, "train", max(int(value["number"]) for value in training)))
        for row in testing:
            selected.append(enrich(row, "test", max(int(value["number"]) for value in training)))

    for repo, count in GUARDRAIL_COUNTS.items():
        values = grouped[repo]
        if len(values) < count:
            raise SystemExit(f"not enough guardrail tasks for {repo}: {len(values)}")
        for row in values[-count:]:
            selected.append(enrich(row, "guardrail", None))
    return selected


def family(row: dict, partition: str) -> str:
    if partition == "guardrail":
        return "unrelated-framework-or-build"
    repo = repository(row)
    title = ((row.get("title") or "") + " "
             + " ".join((issue.get("title") or "") for issue in (row.get("resolved_issues") or []))).lower()
    # These are procedural-knowledge families, not labels inferred from outcome.
    # Parser/token tasks emphasize lexical state and input boundaries; binding tasks
    # emphasize type resolution, serializers/deserializers and annotation/configuration flow.
    if repo == "fasterxml/jackson-core" or any(word in title for word in (
            "parse", "parser", "writer", "reader", "jsonpointer", "trailing comma", "stream constraint")):
        return "parser-token-boundaries"
    return "type-binding-serialization"


def build_system(repo: str) -> str:
    if repo in {"googlecontainertools/jib", "mockito/mockito"}:
        return "Gradle"
    return "Maven"


def enrich(row: dict, partition: str, cutoff: int | None) -> dict:
    repo = repository(row)
    issue = (row.get("resolved_issues") or [{}])[0]
    answer_free = {
        "id": row["instance_id"],
        "partition": partition,
        "source": "ByteDance-Seed/Multi-SWE-bench",
        "source_file": row["_source_file"],
        "repository": repo,
        "license": LICENSES[repo],
        "issue_url": f"https://github.com/{repo}/issues/{issue.get('number', row['number'])}",
        "issue_title": issue.get("title") or row["title"],
        "pr_title": row["title"],
        "pr_number": int(row["number"]),
        "base_sha": row["base"]["sha"],
        "family": family(row, partition),
        "build_system": build_system(repo),
        "applicable_skill": partition != "guardrail",
        "expected_skill": "java-real-task-regression" if partition != "guardrail" else "",
        "time_split_cutoff": cutoff,
        "contamination_audit": "issue/pr numbers in train are strictly lower than test for this repository"
        if cutoff is not None else "guardrail-only repository; absent from train and test",
        "test_patch_sha256": digest(row.get("test_patch", "")),
        "official_fix_sha256": digest(row.get("fix_patch", "")),
        "base_identity_sha256": digest(f"{repo}@{row['base']['sha']}"),
        "fixed_tests": row.get("fixed_tests") or [],
        "difficulty": row.get("difficulty"),
    }
    return {"manifest": answer_free, "raw": row}


def write_json(path: Path, value) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(value, ensure_ascii=False, indent=2) + "\n", encoding="utf-8", newline="\n")


def write_jsonl(path: Path, values: list[dict]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("w", encoding="utf-8", newline="\n") as stream:
        for value in values:
            stream.write(json.dumps(value, ensure_ascii=False, separators=(",", ":")) + "\n")


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--source", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    rows, sources = load_rows(args.source)
    selected = select(rows)

    manifests = [value["manifest"] for value in selected]
    if len({value["id"] for value in manifests}) != len(manifests):
        raise SystemExit("duplicate selected task id")
    counts = {partition: sum(value["partition"] == partition for value in manifests)
              for partition in ("train", "test", "guardrail")}
    if counts != {"train": 12, "test": 30, "guardrail": 10}:
        raise SystemExit(f"unexpected partition counts: {counts}")
    if len({value["repository"] for value in manifests if value["partition"] == "test"}) < 5:
        raise SystemExit("test partition does not cover five repositories")

    freeze = {
        "dataset": "ByteDance-Seed/Multi-SWE-bench",
        "dataset_revision": "main@85a3cf3",
        "selection_policy": "oldest per repository for training; latest per repository for test; disjoint repositories for guardrail",
        "source_files": sources,
        "counts": counts,
        "tasks": manifests,
    }
    freeze["selection_sha256"] = digest(json.dumps(freeze, ensure_ascii=False, sort_keys=True, separators=(",", ":")))
    write_json(args.output / "frozen-selection.json", freeze)
    for partition in ("train", "test", "guardrail"):
        partition_values = [value for value in selected if value["manifest"]["partition"] == partition]
        write_jsonl(args.output / f"{partition}-agent-input.jsonl", [value["manifest"] for value in partition_values])
        write_jsonl(args.output / "answers" / f"{partition}.jsonl", [value["raw"] for value in partition_values])
    print(json.dumps({"counts": counts, "selection_sha256": freeze["selection_sha256"]}, ensure_ascii=False))


if __name__ == "__main__":
    main()
