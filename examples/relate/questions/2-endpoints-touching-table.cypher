MATCH (tb:Table {name: $table})<-[q:QUERIES]-(m:Method)
MATCH (e:Endpoint)-[:HANDLED_BY]->(:Method)-[:CALLS*0..25]->(m)
RETURN DISTINCT e.method + ' ' + e.path AS endpoint, m.class + '.' + m.name AS via,
       q.timesPerRequest AS timesPerRequest
ORDER BY endpoint, via
