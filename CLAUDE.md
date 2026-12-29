# CLAUDE.md

Guidance for Claude Code when working in this workspace.

## What this repo is

The **SHARED KERNEL workspace** (`workspace-shared`, directory `shared/`) — one of
THREE sibling workspaces that replaced the old all-in-one `security` workspace
(the owner's verdict, 2026-07-12):

```
Documents/git/
├── shared/    ← THIS repo: identity + channels + the libraries BOTH products could want
├── portal/    ← workspace-portal: the social PORTAL product (+ portal-libs, its own vocabulary)
└── formula/   ← workspace-formula: the F1 GAME product
```

**What belongs in this kernel (the owner's verdict, 2026-09-28):** a GENERIC MECHANISM, not a
product's vocabulary. A unit of work, an outbox, an envelope, a clock, an id — anything whose
name and API do not know what a meme is. Not "whatever more than one repository happens to
import": by that test `user-id` would leave the day the game stops importing it.

On 2026-09-28 three libraries went the other way, to `../portal/portal-libs`: `purge-rule`,
`author-directory` and `meme-deletion`. None of them had ever been listed below among the kernel's
libraries — they arrived one at a time because four portal repositories needed a shared vocabulary
and the estate offered no other home, so the kernel quietly learned what a meme was. Old documents
in `docs/` still name their old paths; they are dated records and say what was true when written.

`account-closure` deliberately stayed: `microservice-security` imports its `ClosureMessages`, so
it is the contract BETWEEN identity and the portal, and identity is shared with the game.

This repository holds the kernel as directories: the
shared libraries (`test-starter`, `config`,
`email`, `password`, `adjustable-clock`, `infrastructure-micronaut-clock`,
`infrastructure-spring-outbox`, `transactional-outbox`,
`orchestration`, `orchestration-test`, `infrastructure-spring-transactions`,
`infrastructure-micronaut-transactions`, `infrastructure-jdbc-transactions`,
`envelope`, `observation`, `user-id`, `voting`, `offline-jwt`), the hexagonal
Micronaut auth service
(`microservice-security`), the mail service (`microservice-email`, BCE Quarkus)
and the Python channel/identity stubs (`microservice-idp`, `microservice-sms`,
`microservice-push`). Until 2026-11-06 each sub-directory was an
independent git repository, gitignored here. The owner's verdict that day: **ONE REPOSITORY PER
WORKSPACE** — so each was folded in with its history (`git subtree add`), at the path it always
had, and the old repositories were archived on GitHub. Next to them the repo versions the aggregating
`pom.xml` (a pure aggregator, **not** a parent pom), the identity/observability
compose files, the cross-estate tooling (`estate.sh` + its map in `estate/*.repos` — clone/pull/status/check
for the three repositories; `infra-smoke.sh`, `aggregate_allure.py`,
`build_features.py`, `build_javadocs.sh`, `build_c4.py`, `allure-serve.sh`) and shared docs
(`docs/`, `todo.md` — the cross-project backlog lives here).

**TWO PRODUCTS, not one (the owner's verdict, 2026-07-11; amended 2026-07-12):**
the social PORTAL (memes, comments, favourites — `../portal`) and the F1 GAME
(`formula-simulator` + its Python `race-sim` + `microservice-paddock`, the game's
social hub — `../formula`) are separate beings that share ONLY identity
(`microservice-security` — one account, one token). Never conflate them in docs
or diagrams. The 2026-07-12 amendment moved paddock to the GAME: its users are
players and its `infra` pulls live game state from the instances.

## How the pieces couple

- Products consume this kernel through **`~/.m2`** (build here first:
  `./mvnw install`) and through the **running identity stack**
  (`docker-compose.identity.yml`, included by each product's compose).
- The compose project name is pinned to `security` in all three workspaces —
  one dev stack, shared volumes, no port fights when both products are up.
- Products' up-scripts (`../portal/infra-up.sh`, `../formula/formula-up.sh`)
  build the kernel themselves; `./infra-smoke.sh` HERE proves the portal
  end to end (`--observability` and `--formula` add those worlds).

## Working in the estate — important

- The estate is THREE repositories, one per workspace (`shared`, `portal`, `formula`). On a
  fresh machine: clone `workspace-shared`, then `./estate.sh clone` fetches the other two.
- A new sub-project is a new DIRECTORY here, added to the aggregator `pom.xml`. It does not get
  a repository of its own.
- One commit can span sub-projects. A sub-project's history from before 2026-11-06 hangs off its
  `Fold <directory> in, with its history` merge commit. `git blame` crosses it on its own;
  `git log` does not, so ask for the older commits by the path the file had in its own repository
  and with `--full-history` (`git log --full-history -- security-system/…`, without the
  `microservice-security/` prefix).
- The pre-consolidation `.git` directories (all branches, reflogs) are kept in
  `../.estate-backup-2026-11-06/`.
- All modules share `com.jrobertgardzinski:*:1.0.0-SNAPSHOT`.
- Every sub-project stays buildable standalone (own parent preserved). Do not
  convert the aggregator into their parent.

## Build & test

```bash
./mvnw clean install          # the whole shared kernel
./mvnw -pl microservice-security -am clean verify   # one project + its deps
```

JDK 25. Wrapper pinned to Maven 3.9.9.

## Conventions

- Javadoc and code comments in **English**.
- Git author is canonical: `Robert Gardziński <jrobertgardzinski@gmail.com>`.
- Backlog lives in `todo.md` (here — cross-project) and each sub-repo's own
  `todo.md`. Read it BEFORE proposing anything; many verdicts are recorded.
