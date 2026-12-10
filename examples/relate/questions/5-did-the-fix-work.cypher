MATCH (fx:Fix)-[rel:FIXES|TRIED]->(x:Finding {kind: $kind})
WITH fx, collect(DISTINCT type(rel)) AS edges
MATCH (fx)-[:PROVED_BY]->(p:Proof)
RETURN fx.branch AS branch, edges, p.verdict AS verdict, p.users AS users,
       p.beforeP95 AS beforeP95Ms, p.afterP95 AS afterP95Ms,
       p.testsAfterFailed AS testsFailedAfter, p.answersSame AS answersSame, p.date AS date
ORDER BY branch, date
