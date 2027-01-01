# Individual Bayesian choice ordering

For each choice name and candidate value, count one positive observation per returned row containing that value and one negative observation per learned proof mentioning that literal. Unknown or unmentioned values start with a uniform prior. For a joint conflict, each participating literal receives a negative observation even when its partner was the decisive factor. The policy deliberately ignores the current prefix. That limitation is the hypothesis under test.

Draw a score for every candidate from Beta(1 + wins, 1 + losses) and try higher scores first. The sampler uses two independent integer-shape gamma draws, in declaration order, from a seeded SplittableRandom. A stable sort preserves order on a tie. Give separate choice activations distinct seeds. The output preserves every alternative, even one with overwhelming negative history. The installed solver owns pruning, propagation and verification.

These scores are heuristic. Answers reflect a search policy, and a single proof can explain many failures. Repeating correlated reports can inflate apparent confidence. The harness must supply compatible history and avoid counting duplicate deliveries. No previous proof is asserted as a logical exclusion by this policy. Time to recount and draw grows with the history size.

The self-test checks the choice-column mapping, joint failure attribution, unrelated evidence, independence from the current prefix, seeded replay, multiset preservation and a strong positive control.
