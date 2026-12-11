MATCH (e:Endpoint)-[:HANDLED_BY]->(first:Method)
MATCH p = (first)-[:CALLS*0..25]->(m:Method)-[q:QUERIES]->(t:Table)
RETURN e.id AS endpoint,
       [n IN nodes(p) WHERE n:Method | {id: n.id, class: n.class, name: n.name}] AS methods,
       t.name AS tbl, t.source AS tableNameFrom, q.timesPerRequest AS timesPerRequest
ORDER BY endpoint, tbl, m.id
