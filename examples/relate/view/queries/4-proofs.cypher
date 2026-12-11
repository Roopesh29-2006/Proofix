MATCH (fx:Fix)-[:PROVED_BY]->(p:Proof)
OPTIONAL MATCH (p)-[:BEFORE]->(b:Run {users: p.users})
OPTIONAL MATCH (p)-[:AFTER]->(a:Run {users: p.users})
OPTIONAL MATCH (fx)-[:FIXES]->(x:Finding)
RETURN fx.branch AS branch, p.id AS proof, p.date AS date, p.verdict AS verdict, p.endpoint AS endpoint,
       p.users AS users, p.beforeP95 AS beforeP95, p.afterP95 AS afterP95,
       p.testsAfterPassed AS testsAfterPassed, p.testsAfterFailed AS testsAfterFailed,
       p.answersSame AS answersSame, b.id AS beforeRun, a.id AS afterRun,
       collect(DISTINCT x.kind) AS branchFixes
ORDER BY date
