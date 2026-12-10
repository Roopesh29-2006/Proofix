MATCH (x:Finding {kind: $kind})<-[:FOUND]-(r:Run)-[:TESTED]->(e:Endpoint)
OPTIONAL MATCH (x)-[:AT]->(m:Method)
RETURN e.method + ' ' + e.path AS endpoint, m.class + '.' + m.name AS at,
       count(r) AS runs, min(r.date) AS firstSeen, max(r.date) AS lastSeen
ORDER BY runs DESC
