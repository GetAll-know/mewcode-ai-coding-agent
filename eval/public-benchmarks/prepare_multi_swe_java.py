import argparse
import json
from pathlib import Path


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser()
    parser.add_argument("--dataset", type=Path, required=True)
    parser.add_argument("--output-dir", type=Path, required=True)
    parser.add_argument("--instance-id", action="append", required=True)
    return parser.parse_args()


def build_prompt(row: dict) -> str:
    sections = [
        "Solve this real public Multi-SWE-bench Java task in the current repository.",
        "Do not use the network, inspect remote repositories, or search git history for the upstream solution.",
        "Modify the implementation, preserve compatibility, and run relevant existing tests when practical.",
        f"Repository: {row['org']}/{row['repo']}",
        f"Task: {row['title']}",
    ]
    if row.get("body"):
        sections.append(f"Pull request description:\n{row['body']}")
    issues = row.get("resolved_issues") or []
    if issues:
        issue_text = []
        for issue in issues:
            issue_text.append(
                f"Issue #{issue.get('number', '')}: {issue.get('title', '')}\n{issue.get('body') or ''}"
            )
        sections.append("Resolved issue context:\n" + "\n\n".join(issue_text))
    return "\n\n".join(sections).strip() + "\n"


def main() -> None:
    args = parse_args()
    selected_ids = list(dict.fromkeys(args.instance_id))
    selected = {}
    with args.dataset.open(encoding="utf-8") as source:
        for line in source:
            row = json.loads(line)
            if row.get("instance_id") in selected_ids:
                selected[row["instance_id"]] = row

    missing = [instance_id for instance_id in selected_ids if instance_id not in selected]
    if missing:
        raise SystemExit(f"Missing instances: {', '.join(missing)}")

    args.output_dir.mkdir(parents=True, exist_ok=True)
    prompts_dir = args.output_dir / "prompts"
    prompts_dir.mkdir(parents=True, exist_ok=True)

    manifests = []
    with (args.output_dir / "dataset.jsonl").open("w", encoding="utf-8", newline="\n") as dataset_out:
        for instance_id in selected_ids:
            row = selected[instance_id]
            dataset_out.write(json.dumps(row, ensure_ascii=False, separators=(",", ":")) + "\n")
            prompt_path = prompts_dir / f"{instance_id}.txt"
            prompt_path.write_text(build_prompt(row), encoding="utf-8", newline="\n")
            manifests.append(
                {
                    "instance_id": instance_id,
                    "org": row["org"],
                    "repo": row["repo"],
                    "number": row["number"],
                    "base_sha": row["base"]["sha"],
                    "title": row["title"],
                    "prompt_path": str(prompt_path.resolve()),
                }
            )

    (args.output_dir / "tasks.json").write_text(
        json.dumps(manifests, ensure_ascii=False, indent=2),
        encoding="utf-8",
        newline="\n",
    )


if __name__ == "__main__":
    main()
