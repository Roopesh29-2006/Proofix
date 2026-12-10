MATCH (m:Method {class: $class})
MATCH (e:Endpoint)-[:HANDLED_BY]->(:Method)-[:CALLS*0..25]->(m)
RETURN e.method + ' ' + e.path AS endpoint, collect(DISTINCT m.name) AS methodsReached
ORDER BY endpoint
