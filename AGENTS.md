# MOOD — Agent Execution Rules

1. **Skill-First Execution**: For every user prompt, identify and load only the best-matching lead skill(s) before acting, then execute strictly using those skills.
2. **Token Efficiency (`token-saver`)**: Always apply `token-saver` practices:
   - Load only skills relevant to the current step (avoid loading unused skills).
   - Search with `rg`/`glob` before reading; read targeted line ranges instead of full files.
   - Keep responses concise and structured; avoid preamble, repetition, and full-file dumps.
   - Never skip required verification or hide errors to save tokens.
3. **Overlap Control (`skill-orchestrator`)**: Pick 1 lead skill + minimal supporting/guardrail skills per task; avoid redundant cross-skill repetition.
