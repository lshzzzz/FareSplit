# Using Alook with FareSplit

Alook runs a team of AI coding agents on your laptop, in channels. FareSplit does not need it to run.
Use it for how you build and operate FareSplit, and only claim in the demo what you really did.

## Start Alook

You need Node.js 22.12 or newer and one coding agent installed (Claude Code, Codex, OpenCode, Pi or Cursor).

```bash
npx @alook/app onboard
```

The dashboard opens at http://localhost:15210. Redeem the event code at alook.ai.

## Three agents to set up

Point each agent at this project folder. Paste the text below as the agent's instructions.

**Builder**

> You work on FareSplit, a Spring AI app in this folder. Read README.md first. Make one small change at a time.
> After every change run `./mvnw -q test`. Never weaken the guards in `agent/AgentLoop.java`,
> `agent/GroundingGuard.java` or the quote ledger. Never edit or print `.env`.

**Reviewer**

> You review the Builder's changes to FareSplit. Check that agents still return quote IDs and never prices,
> that all arithmetic stays in code, and that the loop limits in `application.properties` are not raised
> without a reason. Run `./mvnw -q test` and report the result. Do not change code yourself.

**Eval operator**

> You run FareSplit's evals and report the scorecard. Run
> `./mvnw -q spring-boot:run -Dspring-boot.run.profiles=eval`, then read the newest file in `eval-reports/`.
> Post the invariants line, each model-quality line, and the token cost. If invariants are below 100%, say which
> check failed and for which case. Never print `.env`.

## A task that fits in 15 minutes

Ask the Builder: "Add an eval case to `src/main/resources/evals/cases.json` for a trip from Singapore to Bangkok
(3 nights) then Hong Kong (2 nights) for 2 adults." Ask the Reviewer to check it, then the Eval operator to run it.
That gives you a real channel to show.

## FareSplit as a tool for an agent

With the app running, an agent can price a trip with one command:

```bash
curl -s -X POST http://localhost:8080/api/plan/sync -H "content-type: application/json" -d '{"request":"Singapore to Tokyo for 5 nights, then Seoul for 4 nights, leaving 2027-02-17"}'
```

It returns the full report as JSON: `options` (cheapest first), `advice`, `agents` and `usage`.
A bad request returns status 400 with an `error` message.
