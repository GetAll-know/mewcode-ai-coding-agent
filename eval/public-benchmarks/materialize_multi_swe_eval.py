import argparse
import json
from pathlib import Path


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser()
    parser.add_argument("--dataset", type=Path, required=True)
    parser.add_argument("--predictions", type=Path, required=True)
    parser.add_argument("--output-dir", type=Path, required=True)
    return parser.parse_args()


def command_for(row: dict) -> list[str]:
    repository = f"{row['org']}/{row['repo']}"
    if repository == "googlecontainertools/jib":
        return ["gradlew.bat", "clean", "test", "--continue"]
    if repository == "google/gson":
        return ["mvn.cmd", "clean", "test", "-Dmaven.test.skip=false", "-DfailIfNoTests=false"]
    if repository in {
        "alibaba/fastjson2",
        "fasterxml/jackson-core",
        "fasterxml/jackson-databind",
        "fasterxml/jackson-dataformat-xml",
    }:
        return ["mvn.cmd", "clean", "test", "-Dmaven.test.skip=false", "-DfailIfNoTests=false"]
    raise ValueError(f"Unsupported local evaluation repository: {repository}")


def main() -> None:
    args = parse_args()
    dataset = {}
    with args.dataset.open(encoding="utf-8-sig") as source:
        for line in source:
            if line.strip():
                row = json.loads(line)
                dataset[row["instance_id"]] = row

    predictions = []
    with args.predictions.open(encoding="utf-8-sig") as source:
        for line in source:
            if line.strip():
                predictions.append(json.loads(line))

    args.output_dir.mkdir(parents=True, exist_ok=True)
    manifests = []
    for prediction in predictions:
        instance_id = f"{prediction['org']}__{prediction['repo']}-{prediction['number']}"
        if instance_id not in dataset:
            raise SystemExit(f"Prediction is not present in dataset: {instance_id}")
        row = dataset[instance_id]
        task_dir = args.output_dir / instance_id
        task_dir.mkdir(parents=True, exist_ok=True)
        test_patch_path = task_dir / "official-test.patch"
        fix_patch_path = task_dir / "candidate-fix.patch"
        test_patch_path.write_text(row["test_patch"], encoding="utf-8", newline="\n")
        fix_patch_path.write_text(prediction["fix_patch"], encoding="utf-8", newline="\n")
        manifests.append(
            {
                "instance_id": instance_id,
                "org": row["org"],
                "repo": row["repo"],
                "number": row["number"],
                "base_sha": row["base"]["sha"],
                "test_patch_path": str(test_patch_path.resolve()),
                "fix_patch_path": str(fix_patch_path.resolve()),
                "test_command": command_for(row),
            }
        )

    (args.output_dir / "evaluation-tasks.json").write_text(
        json.dumps(manifests, ensure_ascii=False, indent=2),
        encoding="utf-8",
        newline="\n",
    )


if __name__ == "__main__":
    main()
