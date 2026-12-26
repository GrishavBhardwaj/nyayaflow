# NyayaFlow

Takes an Indian cheque-dishonour complaint (Section 138, Negotiable Instruments Act) from filing to a reasoned **draft** order.
AI prepares the papers and argues both sides. A human judge records every finding and makes the decision.

> **AI-assisted draft. Not a judgment.** This is a demo on synthetic cases only. No lawyer has checked its law, its answers or
> its results. Do not use it for a real case or for legal advice.

## What it does

1. **Intake:** upload the papers. OCR and AI read them, and a person confirms every detail.
2. **Checklist:** code, not AI, works out the time limits and legal requirements and shows each step.
3. **Arguments:** separate AI teams argue for the complainant and the accused, then answer each other once.
4. **Analysis:** a source check, a neutral analysis and a critic.
5. **Decision:** the judge records a finding on each issue. Only then is the order drafted.
6. **Case desk:** source papers beside the draft, full trace, versions, reopen, and no bulk accept.

Courts: Delhi and Gurugram district courts. Papers: English and Hindi.

## Built with

Java 25 and Spring Boot 4, React and TypeScript, PostgreSQL 18 with pgvector, Tesseract OCR, Docker Compose.

## Run it

You need only Docker.

```sh
docker compose up -d --build --wait
```

Open <http://localhost:8088>. Demo users are `clerk`, `judge`, `lawyer` and `admin`; the password is in
[.env.example](.env.example). The defaults there are for a local demo only.

Load the sample cases:

```sh
docker compose run --rm tools sh -c "cp /work/cases/*.mjs . && APP_URL=http://backend:8080 node load.mjs"
```

## Test it

```sh
bash test.sh        # or test.cmd on Windows
```

No AI is used: the tests replay recorded answers. `bash test.sh --keep` leaves the sample cases filled in at
<http://localhost:8099>.

## The AI step

The web app never calls a model. It writes job folders, and the owner of a Claude plan runs them by typing
`/run-case <case number>` in Claude Code opened on this folder. Other users would need the paid API, which is not built yet.

## Status and limits

The MVP is built. The evaluation is partial: see [the progress and to-do list](docs/milestone-7-progress.md).

- The law library has no High Court rulings or court vacations, and covers 2026 only.
- Every rule and holiday is marked `unverified` until a lawyer confirms it.
- Not built: retention settings, adding a field the AI missed entirely, limiting users to their own court.

More: [architecture](docs/architecture.html) (download and open in a browser), [project notes](CLAUDE.md).
