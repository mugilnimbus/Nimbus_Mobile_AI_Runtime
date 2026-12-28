# ADR 0010: A chat that is too long goes on without its oldest turns

| Field | Value |
|---|---|
| Status | Accepted |
| Version | v2.0.0 |
| Requirements | US-007, AC-007.2, AC-007.4 to AC-007.6 |

## Context

| Force | Detail |
|---|---|
| Problem | A full chat was refused, and every app had to shorten it itself |
| Constraint | LiteRT-LM cannot remove old turns from a chat in memory. The rest must be read again |
| Constraint | LiteRT-LM has no function that counts tokens |

## Decision

The server leaves out the oldest questions with their answers, for every app. Instructions, tools and the newest question always stay. Half of what can leave goes at once. The `completed` event says how many turns the model did not read. Only the person can turn it off.

The engine counts the tokens. The server asks for the chat with a filler as long as the context, and LiteRT-LM refuses it with the exact count.

## Alternatives

| Option | Rejected because |
|---|---|
| Refuse the chat, and let each app shorten it | Each app must build the same rule, without a way to count |
| Leave out one turn with each question | The engine reads the whole chat again each time |
| An option for the client app | The person decides it once, for all apps |
| A summary of the old turns | One more answer from the model: more time and battery, and it can contain errors |

## Consequences

| Effect | Detail |
|---|---|
| ✅ Benefit | A chat does not stop because it is full |
| ⚠️ Cost | The model can miss an old fact and still answer. The app gets the count, and can put important facts in its instructions |
| ⚠️ Cost | The turn that rolls waits until the rest of the chat is read again: about 3 s with a context of 4,096 tokens |
