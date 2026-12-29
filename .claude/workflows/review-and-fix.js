export const meta = {
  name: "review-and-fix",
  description:
    "Review the current change against sofalog rules, verify findings, auto-fix confirmed ones, then gate with /verify",
  whenToUse:
    'After finishing a piece of development, before committing. args: {scope?: "auto"|"uncommitted"|"branch", base?: "main", maxRounds?: 2, focus?: "free text"}',
  phases: [
    {
      title: "Scope",
      detail: "work out what changed and which areas it touches",
    },
    { title: "Review", detail: "one reviewer per relevant dimension" },
    {
      title: "Verify",
      detail: "one skeptic per dimension tries to refute its findings",
    },
    {
      title: "Fix",
      detail: "apply confirmed, non-decision findings to the working tree",
    },
    {
      title: "Gate",
      detail:
        "run the /verify checks; fix what the change broke; bounded rounds",
    },
  ],
};

// ---------------------------------------------------------------------------
// Inputs
// ---------------------------------------------------------------------------
const opts = args && typeof args === "object" ? args : {};
const SCOPE_MODE = opts.scope || "auto"; // auto | uncommitted | branch
const BASE = opts.base || "main";
const MAX_ROUNDS = Math.max(0, Math.min(Number(opts.maxRounds ?? 2), 4));
const FOCUS = opts.focus
  ? `\nThe user asked for extra attention on: ${opts.focus}\n`
  : "";

// ---------------------------------------------------------------------------
// Schemas
// ---------------------------------------------------------------------------
const SCOPE_SCHEMA = {
  type: "object",
  properties: {
    empty: {
      type: "boolean",
      description: "true when there is nothing to review",
    },
    diff_command: {
      type: "string",
      description: "exact shell command that prints the diff under review",
    },
    untracked: {
      type: "array",
      items: { type: "string" },
      description:
        "new untracked files that belong to the change (read them whole)",
    },
    files: { type: "array", items: { type: "string" } },
    areas: {
      type: "object",
      properties: {
        go: { type: "boolean" },
        frontend: { type: "boolean" },
        android: { type: "boolean" },
        migrations: { type: "boolean" },
        api_spec: {
          type: "boolean",
          description: "api/openapi.yaml or any route/DTO change",
        },
        docs: { type: "boolean", description: "SPEC.md, CLAUDE.md, skills" },
        fixtures: {
          type: "boolean",
          description: "fixtures/ or a rule mirrored between Go and Kotlin",
        },
      },
      required: [
        "go",
        "frontend",
        "android",
        "migrations",
        "api_spec",
        "docs",
        "fixtures",
      ],
    },
    summary: {
      type: "string",
      description: "two or three sentences: what the change does",
    },
  },
  required: ["empty", "diff_command", "untracked", "files", "areas", "summary"],
};

const FINDINGS_SCHEMA = {
  type: "object",
  properties: {
    findings: {
      type: "array",
      items: {
        type: "object",
        properties: {
          file: { type: "string" },
          line: { type: "integer" },
          severity: { type: "string", enum: ["bug", "rule", "cleanup"] },
          summary: {
            type: "string",
            description: "the defect, one or two sentences",
          },
          failure_scenario: {
            type: "string",
            description:
              "concrete input/state -> wrong result, or the exact rule broken (cite D-0xx / CLAUDE.md section)",
          },
          fix_hint: { type: "string" },
          needs_decision: {
            type: "boolean",
            description:
              "true if fixing it means changing a D-0xx decision, SPEC.md/CLAUDE.md rules, an applied migration, a public /api/v1 response shape, or adding a dependency",
          },
        },
        required: [
          "file",
          "line",
          "severity",
          "summary",
          "failure_scenario",
          "fix_hint",
          "needs_decision",
        ],
      },
    },
  },
  required: ["findings"],
};

const VERDICTS_SCHEMA = {
  type: "object",
  properties: {
    verdicts: {
      type: "array",
      items: {
        type: "object",
        properties: {
          index: { type: "integer" },
          real: { type: "boolean" },
          needs_decision: { type: "boolean" },
          reason: { type: "string" },
        },
        required: ["index", "real", "needs_decision", "reason"],
      },
    },
  },
  required: ["verdicts"],
};

const FIX_SCHEMA = {
  type: "object",
  properties: {
    applied: {
      type: "array",
      items: {
        type: "object",
        properties: { ref: { type: "string" }, what: { type: "string" } },
        required: ["ref", "what"],
      },
    },
    skipped: {
      type: "array",
      items: {
        type: "object",
        properties: { ref: { type: "string" }, why: { type: "string" } },
        required: ["ref", "why"],
      },
    },
  },
  required: ["applied", "skipped"],
};

const GATE_SCHEMA = {
  type: "object",
  properties: {
    passed: { type: "boolean" },
    stages: {
      type: "array",
      items: {
        type: "object",
        properties: {
          stage: { type: "string" },
          result: { type: "string", enum: ["pass", "fail", "skipped"] },
          note: { type: "string" },
        },
        required: ["stage", "result", "note"],
      },
    },
    failures: {
      type: "array",
      items: {
        type: "object",
        properties: {
          stage: { type: "string" },
          detail: {
            type: "string",
            description: "exact error output, file:line where available",
          },
          caused_by_change: {
            type: "boolean",
            description:
              "true if it touches a file in the change or follows from it; false if pre-existing",
          },
        },
        required: ["stage", "detail", "caused_by_change"],
      },
    },
  },
  required: ["passed", "stages", "failures"],
};

// ---------------------------------------------------------------------------
// 1. Scope
// ---------------------------------------------------------------------------
phase("Scope");
const scopeRule =
  {
    auto: `If the working tree has uncommitted changes (staged, unstaged, or untracked non-ignored files), review exactly those: diff_command is "git diff HEAD". Otherwise review the branch against ${BASE}: diff_command is "git diff ${BASE}...HEAD".`,
    uncommitted:
      'Review only uncommitted changes: diff_command is "git diff HEAD".',
    branch: `Review everything on this branch plus uncommitted work: diff_command is "git diff $(git merge-base ${BASE} HEAD)".`,
  }[SCOPE_MODE] || 'Use "git diff HEAD".';

const scope = await agent(
  `Work out what change is under review in this repository. Do not modify anything.

${scopeRule}
List untracked files with "git status --porcelain" and include the ones that are part of the change (never anything under data/, build output, or node_modules).
Ignore generated build output (server/web/dist/**, androidApp/build/**) in "files" and "areas".

Set areas from the changed paths: go = server/**/*.go; frontend = frontend/src/**; android = androidApp/**; migrations = server/migrations/**; api_spec = api/openapi.yaml or a handler/DTO change; docs = SPEC.md, CLAUDE.md, .claude/**; fixtures = fixtures/** or a change to a rule that CLAUDE.md says exists in both Go and Kotlin (Up Next, status, aired, upcoming, stats, backup, sync config/commands).
Read enough of the diff to write a short summary of what the change does.`,
  { label: "scope", schema: SCOPE_SCHEMA, effort: "low" },
);

if (
  !scope ||
  scope.empty ||
  scope.files.length + scope.untracked.length === 0
) {
  log("Nothing to review.");
  return { status: "nothing_to_review", scope };
}
log(
  `Reviewing ${scope.files.length + scope.untracked.length} files — ${scope.summary}`,
);

// ---------------------------------------------------------------------------
// 2+3. Review dimensions -> per-dimension adversarial verify (pipelined)
// ---------------------------------------------------------------------------
const A = scope.areas;
const CONTEXT = `The change under review: ${scope.summary}
Diff: run \`${scope.diff_command}\`${scope.untracked.length ? `; also read these new untracked files whole: ${scope.untracked.join(", ")}` : ""}.
Changed files: ${scope.files.join(", ")}
${FOCUS}
CLAUDE.md holds only the cross-cutting rules; each feature's own rules are in its notes file. Before judging, open .claude/skills/video-features/SKILL.md and (for Android or the /video/sync/, token and pairing routes) .claude/skills/android-and-sync/SKILL.md, and read the notes of every feature the changed files belong to.
Read surrounding code as needed, but report only defects the CHANGE introduces or makes worse — not pre-existing ones, not style (gofmt/prettier own formatting). Do NOT edit any file. Every finding needs a concrete failure scenario or the exact rule it breaks; if you cannot state one, drop it. An empty list is a good answer.`;

const DIMENSIONS = [
  {
    key: "correctness",
    when: true,
    prompt: `You are reviewing for CORRECTNESS BUGS: logic errors, wrong conditions, off-by-one, nil/null handling, error paths that swallow or mis-map errors, races in runners/goroutines, transactions that commit half a change, wrong HTTP status for a service error, SPA state that goes stale or double-submits, Kotlin coroutine/Flow misuse. Trace each suspicious path with real inputs.`,
  },
  {
    key: "backend-rules",
    when: A.go || A.migrations,
    prompt: `You are reviewing the Go change against sofalog's backend rules in CLAUDE.md. Check specifically:
- Layering: handlers decode/validate/call ONE service function/encode; no domain conditional in a handler; service/store never touch net/http; SQL only in store*.go (plus common/status.go and videotest).
- D-037: a video feature package imports only video/common, never a sibling feature (tests excepted).
- SQL portable to SQLite AND Postgres; no dialect-specific functions; no spliced fragments where a compile-time constant is the pattern.
- Polymorphic tables: every join/predicate carries target_type with target_id. user_watch_history is never LEFT JOINed (use EXISTS). Every personal-state query filters on the user id.
- D-010: status written only by common/status.go; progress never stored. D-012 EligibleEpisode spliced verbatim where used.
- D-038: no "today" from a bare UTC instant — ClockFor/ClockIn only.
- Migrations: append-only numbered files, one logical change, never edit an applied one; schema changes keep catalog tables free of user_id/status/rating.
- Every delete path through a polymorphic table removes the rows explicitly in the same transaction.`,
  },
  {
    key: "contract",
    when: A.go || A.api_spec || A.docs || A.migrations || A.frontend,
    prompt: `You are reviewing the CONTRACT side of the change:
- Every /api/v1 route or DTO field added/changed has its api/openapi.yaml update in this same change; no existing response shape is broken (fields may only be added).
- If the change contradicts or extends a rule written in SPEC.md, CLAUDE.md or a feature's notes file under .claude/skills/*/notes/, those files are updated in the same change (CLAUDE.md: "never leave the two disagreeing"). Flag stale prose that now describes the old behaviour.
- The SPA's API client (features/*/api.js) matches the server's shapes and status codes for changed routes.
- Error envelope codes and status mapping are consistent with neighbouring routes.
Report a missing doc/spec update as severity "rule" with needs_decision=false (writing the doc is mechanical) UNLESS the code itself contradicts a D-0xx decision — then needs_decision=true.`,
  },
  {
    key: "local-first-security",
    when: A.go || A.frontend || A.android,
    prompt: `You are reviewing for LOCAL-FIRST and SECRET-HANDLING rules:
- No provider call (TMDB, Steam, OMDb, Jellyfin, YouTube) on a render path outside the call sites CLAUDE.md lists; never from a handler; never in a bare loop.
- No provider image URL reaches the browser; images go through the proxies; data/assets vs data/cache kept separate; no absolute paths stored; nothing writes into data/.
- Secrets (TMDB key, OMDb key, session ids, API tokens, Jellyfin key, OIDC secret) never in a response (except the OMDb key on the token-only config route), never logged, never in an error string; provider errors redacted.
- Auth: personal state filtered by user; API tokens refused on /api/v1/auth/; tokenMayReach allow-list respected; BASE_URL never derived from Host/X-Forwarded-*; cookies/CSRF assumptions intact.
- Android (D-049): no Google dependency in the foss flavor or in a shared configuration (implementation, fossImplementation); src/main imports no Google class; the Play Billing Library as playImplementation is the only Google dependency the play flavor may have; secrets kept out of Room/backups/logs; cleartext only as the rules allow.`,
  },
  {
    key: "frontend-rules",
    when: A.frontend,
    prompt: `You are reviewing the Svelte SPA change against CLAUDE.md's frontend rules:
- Time (D-038): instants rendered through src/lib/time.js in effective_timezone; never toLocaleString/getHours/getDate/new Date(y,m,d) on an instant; plain dates via formatDay.
- Relative asset/API paths only (base './'); no absolute "/assets/" or "/api/v1" literals.
- Images: both variants offered via posterSrcset/backdropSrcset + sizes; no provider image hosts.
- Lists keyed by (target_type, id) where both kinds appear; refetch-not-patch where CLAUDE.md says the server owns the answer; seq guards on reloads.
- Dialog rules: one mounted focus trap at a time; navigation only through anchors (no programmatic navigation).
- No provider disclaimer outside Settings → Data Sources.
- Accessibility basics on new controls (labels, aria-pressed only on real toggles).`,
  },
  {
    key: "android-parity",
    when: A.android || A.fixtures,
    prompt: `You are reviewing the Android/Kotlin side and Go↔Kotlin PARITY:
- Rules that exist in both Go and Kotlin (Up Next, status, aired, upcoming, stats, backup document/restore, sync config/commands, person, discover) changed on one side must change on the other AND in fixtures/video-rules/*.json; the fixture tests on both sides must still describe the same behaviour.
- D-040 linked protocol: camelCase wire, TMDB-addressed targets (never local ids on the wire), commands carry instants not "now", push-then-pull ordering, no background work, no bulk-shaped commands.
- Local-first on device: UI reads only Room; provider fetches only where CLAUDE.md allows (foreground refresher, pull-to-refresh, page views).
- Compose/coroutine correctness: work off the main thread, cancellation respected, no leaked scopes.`,
  },
].filter((d) => d.when);

log(`Dimensions: ${DIMENSIONS.map((d) => d.key).join(", ")}`);

const perDimension = await pipeline(
  DIMENSIONS,
  (d) =>
    agent(`${d.prompt}\n\n${CONTEXT}`, {
      label: `review:${d.key}`,
      phase: "Review",
      schema: FINDINGS_SCHEMA,
    }),
  (review, d) => {
    const findings = (review && review.findings) || [];
    if (!findings.length) return { key: d.key, confirmed: [], rejected: [] };
    const listed = findings
      .map(
        (f, i) =>
          `[${i}] ${f.file}:${f.line} (${f.severity}) ${f.summary}\n    scenario: ${f.failure_scenario}\n    reviewer says needs_decision=${f.needs_decision}`,
      )
      .join("\n");
    return agent(
      `You are a skeptical second reviewer. Another reviewer (dimension "${d.key}") claims the findings below about this change. For EACH, try to REFUTE it: read the actual code at that location and its callers, check whether the scenario can really happen, whether the rule really applies (CLAUDE.md or the feature's notes file under .claude/skills/*/notes/ often has a deliberate exception), and whether it is pre-existing rather than introduced by the change. Mark real=false when refuted or when you are not convinced. Also judge needs_decision independently: true only if the fix requires changing a D-0xx decision, SPEC.md/CLAUDE.md rules, an applied migration, a public /api/v1 response shape, or adding a dependency. Do NOT edit any file.

${CONTEXT}

Findings:
${listed}`,
      { label: `verify:${d.key}`, phase: "Verify", schema: VERDICTS_SCHEMA },
    ).then((v) => {
      const byIndex = new Map(
        ((v && v.verdicts) || []).map((x) => [x.index, x]),
      );
      const confirmed = [],
        rejected = [];
      findings.forEach((f, i) => {
        const verdict = byIndex.get(i);
        if (verdict && verdict.real)
          confirmed.push({
            ...f,
            dimension: d.key,
            needs_decision: verdict.needs_decision || f.needs_decision,
            verify_note: verdict.reason,
          });
        else
          rejected.push({
            ...f,
            dimension: d.key,
            verify_note: verdict ? verdict.reason : "no verdict returned",
          });
      });
      return { key: d.key, confirmed, rejected };
    });
  },
);

// Barrier is deliberate: dedup across dimensions before one fixer sees them.
const results = perDimension.filter(Boolean);
const seen = new Set();
const confirmed = [];
for (const r of results) {
  for (const f of r.confirmed) {
    const k = `${f.file}:${f.line}`;
    if (seen.has(k)) continue;
    seen.add(k);
    confirmed.push(f);
  }
}
const rejected = results.flatMap((r) => r.rejected);
const needsDecision = confirmed.filter((f) => f.needs_decision);
const toFix = confirmed.filter((f) => !f.needs_decision);
toFix.forEach((f, i) => {
  f.ref = `F${i + 1}`;
});
needsDecision.forEach((f, i) => {
  f.ref = `D${i + 1}`;
});
const droppedDims = DIMENSIONS.length - results.length;
if (droppedDims)
  log(
    `${droppedDims} review dimension(s) failed to return — coverage is incomplete.`,
  );
log(
  `${confirmed.length} confirmed (${toFix.length} to fix, ${needsDecision.length} need your decision), ${rejected.length} rejected by verification.`,
);

// ---------------------------------------------------------------------------
// 4. Fix
// ---------------------------------------------------------------------------
const FIX_RULES = `Rules for fixing:
- Edit the working tree only. Never commit, stage, stash, push, switch branches, or run git commands that change state.
- Never edit an applied migration (server/migrations/sql/*.sql that exists on ${BASE}); never touch data/.
- Do not add Go modules, npm packages or Gradle dependencies.
- If a fix changes an /api/v1 route or DTO, update api/openapi.yaml in the same pass. If it changes behaviour that SPEC.md, CLAUDE.md or a feature's notes file under .claude/skills/*/notes/ describe, update that prose too. If it changes a rule shared by Go and Kotlin, update both sides and the fixture.
- Keep each fix minimal and in the surrounding code's style; add or adjust a test when the fix is a behaviour change and a test file for that code exists.
- If a fix turns out to need a design decision, or you are not confident it is right, skip it and say why.`;

const fixLog = { applied: [], skipped: [] };
phase("Fix");
if (toFix.length) {
  const listed = toFix
    .map(
      (f) =>
        `${f.ref} [${f.dimension}/${f.severity}] ${f.file}:${f.line} — ${f.summary}\n    why: ${f.failure_scenario}\n    hint: ${f.fix_hint}\n    verifier: ${f.verify_note}`,
    )
    .join("\n");
  const fixed = await agent(
    `Fix the confirmed review findings below in this repository. They were found by reviewers and confirmed by an independent skeptic.

${CONTEXT.replace("Do NOT edit any file.", "")}

${FIX_RULES}

Findings to fix (refer to them by ref):
${listed}`,
    { label: "fix:findings", phase: "Fix", schema: FIX_SCHEMA },
  );
  if (fixed) {
    fixLog.applied.push(...fixed.applied);
    fixLog.skipped.push(...fixed.skipped);
  }
  log(`Fixed ${fixLog.applied.length}, skipped ${fixLog.skipped.length}.`);
} else {
  log("No auto-fixable findings.");
}

// ---------------------------------------------------------------------------
// 5. Gate — bounded fix loop
// ---------------------------------------------------------------------------
phase("Gate");
const androidGate =
  A.android || A.fixtures
    ? '\nThe change touches Android or shared fixtures, so ALSO run, as an extra stage "android unit tests": `cd androidApp && ./gradlew testFossDebugUnitTest testPlayDebugUnitTest --console=plain` (it may take several minutes; run it in the background and wait if needed). If androidApp/local.properties or the SDK is missing, mark it skipped.'
    : "";
const gatePrompt = `Run the full sofalog gate exactly as .claude/commands/verify.md describes (all five stages, in order, with its skip rules). Do NOT fix or edit anything.${androidGate}
For every failure, decide caused_by_change: true if it is in, or follows from, these changed files: ${scope.files.concat(scope.untracked).join(", ")} — or from fixes applied to them; false if it is clearly pre-existing and unrelated. passed = no stage failed.`;

let gate = await agent(gatePrompt, {
  label: "gate:1",
  phase: "Gate",
  schema: GATE_SCHEMA,
});
let round = 0;
while (gate && !gate.passed && round < MAX_ROUNDS) {
  const ours = gate.failures.filter((f) => f.caused_by_change);
  if (!ours.length) {
    log("Remaining gate failures look pre-existing; not touching them.");
    break;
  }
  round++;
  log(
    `Gate failed (${ours.length} caused by the change) — fix round ${round}/${MAX_ROUNDS}.`,
  );
  const fixed = await agent(
    `The project gate failed after a change. Fix the failures below that the change caused.

${CONTEXT.replace("Do NOT edit any file.", "")}

${FIX_RULES}

Gate failures:
${ours.map((f, i) => `G${round}.${i + 1} [${f.stage}] ${f.detail}`).join("\n")}`,
    { label: `fix:gate-${round}`, phase: "Gate", schema: FIX_SCHEMA },
  );
  if (!fixed || !fixed.applied.length) {
    if (fixed) fixLog.skipped.push(...fixed.skipped);
    log("Fixer could not apply anything; stopping the loop.");
    break;
  }
  fixLog.applied.push(...fixed.applied);
  fixLog.skipped.push(...fixed.skipped);
  gate = await agent(gatePrompt, {
    label: `gate:${round + 1}`,
    phase: "Gate",
    schema: GATE_SCHEMA,
  });
}
if (gate && !gate.passed && round >= MAX_ROUNDS)
  log(`Gate still failing after ${MAX_ROUNDS} fix round(s) — stopping.`);

// ---------------------------------------------------------------------------
// Report
// ---------------------------------------------------------------------------
const brief = (f) => ({
  ref: f.ref,
  dimension: f.dimension,
  severity: f.severity,
  where: `${f.file}:${f.line}`,
  summary: f.summary,
  why: f.failure_scenario,
  verifier: f.verify_note,
});
return {
  status: gate && gate.passed ? "gate_passed" : "gate_failing",
  scope: {
    diff: scope.diff_command,
    files: scope.files.length + scope.untracked.length,
    areas: scope.areas,
    summary: scope.summary,
  },
  dimensions: DIMENSIONS.map((d) => d.key),
  fixed: fixLog.applied,
  skipped_by_fixer: fixLog.skipped,
  needs_your_decision: needsDecision.map(brief),
  confirmed: toFix.map(brief),
  rejected_count: rejected.length,
  rejected: rejected.map((f) => ({
    dimension: f.dimension,
    where: `${f.file}:${f.line}`,
    summary: f.summary,
    verifier: f.verify_note,
  })),
  gate: gate
    ? { passed: gate.passed, stages: gate.stages, failures: gate.failures }
    : null,
  fix_rounds: round,
  note: "Nothing was committed. Review the working-tree diff, then commit or /ship.",
};
