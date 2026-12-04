parser grammar HuaweiDwsParser;

options {
    tokenVocab = HuaweiDwsLexer;
}

singleStatement
    : statement SEMI* EOF
    ;

statement
    : query                                                                                                  #queryStatement
    | withClause? INSERT OVERWRITE? INTO? qualifiedName (AS? alias=identifier)?
      (LPAREN columnList RPAREN)?
      (query | DEFAULT VALUES)
      (onDuplicateKeyClause | onConflictClause)?
      returningClause?                                                                                       #insertStatement
    | CREATE (GLOBAL | LOCAL)? (TEMP | TEMPORARY | UNLOGGED)? TABLE (IF NOT EXISTS)? qualifiedName
      (LPAREN columnList RPAREN)?
      tableOption*
      AS query
      (WITH NO? DATA)?                                                                                       #createTableAsStatement
    | CREATE (OR REPLACE)? (TEMP | TEMPORARY)? VIEW (IF NOT EXISTS)? qualifiedName
      (LPAREN columnList RPAREN)?
      (WITH LPAREN storageParameterList RPAREN)?
      AS query
      (WITH (CASCADED | LOCAL)? CHECK OPTION)?                                                               #createViewStatement
    | CREATE INCREMENTAL? MATERIALIZED VIEW (IF NOT EXISTS)? qualifiedName
      (LPAREN columnList RPAREN)?
      tableOption*
      AS query
      (WITH NO? DATA)?                                                                                       #createMaterializedViewStatement
    | withClause? UPDATE ONLY? qualifiedName (AS? alias=identifier)?
      SET updateAssignment (COMMA updateAssignment)*
      (FROM tableReferenceList)?
      (WHERE where=expression)?
      returningClause?                                                                                       #updateStatement
    | withClause? DELETE FROM ONLY? qualifiedName (AS? alias=identifier)?
      (USING tableReferenceList)?
      (WHERE where=expression)?
      returningClause?                                                                                       #deleteStatement
    | withClause? MERGE INTO qualifiedName (AS? targetAlias=identifier)?
      USING mergeSource
      ON mergeCondition=expression
      mergeClause+                                                                                           #mergeStatement
    | SET (SESSION | LOCAL)? CURRENT_SCHEMA (TO | EQ) (qualifiedName | STRING_LITERAL)                       #setCurrentSchemaStatement
    | SET (SESSION | LOCAL)? SEARCH_PATH (TO | EQ) schemaPathItem (COMMA schemaPathItem)*                    #setSearchPathStatement
    | USE qualifiedName                                                                                      #useSchemaStatement
    | SET (SESSION | LOCAL)? qualifiedName (TO | EQ) setValue (COMMA setValue)*                              #setGenericStatement
    | utilityStmt                                                                                            #utilityStatement
    ;

utilityStmt
    : TRUNCATE TABLE? qualifiedName (COMMA qualifiedName)* (CASCADE | RESTRICT)?
    | DROP (TABLE | MATERIALIZED? VIEW | INDEX | SCHEMA | DATABASE) (IF EXISTS)? qualifiedName (COMMA qualifiedName)* (CASCADE | RESTRICT)?
    | ANALYZE qualifiedName? (LPAREN columnList RPAREN)?
    | VACUUM qualifiedName?
    | BEGIN (WORK | TRANSACTION)?
    | COMMIT (WORK | TRANSACTION)?
    | ROLLBACK (WORK | TRANSACTION)?
    | START TRANSACTION
    | RESET (ALL | qualifiedName)
    ;

schemaPathItem
    : qualifiedName
    | STRING_LITERAL
    | DEFAULT
    ;

setValue
    : expression
    | DEFAULT
    ;

// ===================== Table Options (Huawei DWS MPP) =====================

tableOption
    : WITH LPAREN storageParameterList RPAREN
    | TABLESPACE identifier
    | ON COMMIT (PRESERVE ROWS | DELETE ROWS | DROP)
    | DISTRIBUTE BY distributeSpec
    | TO (GROUP identifier | NODE LPAREN columnList RPAREN)
    | PARTITION BY (RANGE | LIST | HASH) LPAREN columnList RPAREN (LPAREN partitionDef (COMMA partitionDef)* RPAREN)?
    ;

storageParameterList
    : storageParameter (COMMA storageParameter)*
    ;

storageParameter
    : qualifiedName (EQ storageParameterValue)?
    ;

storageParameterValue
    : identifier
    | STRING_LITERAL
    | NUMBER_LITERAL
    | TRUE
    | FALSE
    | DEFAULT
    ;

distributeSpec
    : HASH LPAREN columnList RPAREN
    | REPLICATION
    | ROUNDROBIN
    | (RANGE | LIST) LPAREN columnList RPAREN (LPAREN partitionDef (COMMA partitionDef)* RPAREN)?
    ;

partitionDef
    : PARTITION identifier (VALUES (LESS THAN LPAREN partitionBoundList RPAREN | LPAREN partitionBoundList RPAREN) | START LPAREN expression RPAREN (END LPAREN expression RPAREN)?)? (TABLESPACE identifier)?
    ;

partitionBoundList
    : partitionBound (COMMA partitionBound)*
    ;

partitionBound
    : expression
    | MAXVALUE
    ;

// ===================== INSERT / UPDATE / MERGE Clauses =====================

onDuplicateKeyClause
    : ON DUPLICATE KEY UPDATE (NOTHING | updateAssignment (COMMA updateAssignment)*)
    ;

onConflictClause
    : ON CONFLICT (LPAREN conflictTarget (COMMA conflictTarget)* RPAREN | ON CONSTRAINT identifier)?
      DO (NOTHING | UPDATE SET updateAssignment (COMMA updateAssignment)* (WHERE expression)?)
    ;

conflictTarget
    : expression
    ;

updateAssignment
    : targetCol=qualifiedName EQ expressionOrDefault                                                         #singleUpdateAssignment
    | LPAREN columnList RPAREN EQ (LPAREN query RPAREN | expression)                                         #multiUpdateAssignment
    ;

expressionOrDefault
    : expression
    | DEFAULT
    ;

returningClause
    : RETURNING selectItem (COMMA selectItem)*
    ;

mergeSource
    : qualifiedName (AS? sourceAlias=identifier)?                                                            #mergeTableSource
    | LPAREN query RPAREN (AS? sourceAlias=identifier)?                                                      #mergeSubquerySource
    ;

mergeClause
    : WHEN MATCHED (AND matchedCond=expression)? THEN
      ( UPDATE SET updateAssignment (COMMA updateAssignment)* (WHERE matchedWhere=expression)?
      | DELETE (WHERE matchedWhere=expression)?
      )                                                                                                      #mergeMatchedClause
    | WHEN NOT MATCHED (AND notMatchedCond=expression)? THEN
      INSERT (LPAREN columnList RPAREN)?
      VALUES LPAREN expressionOrDefault (COMMA expressionOrDefault)* RPAREN
      (WHERE notMatchedWhere=expression)?                                                                    #mergeNotMatchedClause
    ;

// ===================== Query & CTE =====================

query
    : withClause? queryNoWith
    ;

withClause
    : WITH RECURSIVE? cteDefinition (COMMA cteDefinition)*
    ;

cteDefinition
    : name=identifier (LPAREN columnList RPAREN)? AS (NOT? MATERIALIZED)? LPAREN query RPAREN
    ;

queryNoWith
    : queryTerm
      (ORDER BY sortItem (COMMA sortItem)*)?
      limitOffsetClause*
      lockingClause*
    ;

limitOffsetClause
    : LIMIT (expression | ALL) (OFFSET expression)?
    | OFFSET expression (ROW | ROWS)?
    | FETCH (FIRST | NEXT) expression? (ROW | ROWS) (ONLY | WITH TIES)
    ;

lockingClause
    : FOR (UPDATE | NO KEY UPDATE | SHARE | KEY SHARE) (OF qualifiedName (COMMA qualifiedName)*)? (NOWAIT | SKIP_ LOCKED)?
    ;

queryTerm
    : queryPrimary                                                                                           #queryTermDefault
    | left=queryTerm operator=(UNION | INTERSECT | EXCEPT | MINUS) setQuantifier=(ALL | DISTINCT)? right=queryTerm #setOperation
    ;

queryPrimary
    : querySpecification                                                                                     #queryPrimaryDefault
    | LPAREN query RPAREN                                                                                    #parenthesizedQuery
    | VALUES LPAREN expressionList RPAREN (COMMA LPAREN expressionList RPAREN)*                              #inlineValuesQuery
    ;

querySpecification
    : SELECT (ALL | DISTINCT (ON LPAREN distinctOnExprs=expressionList RPAREN)?)?
      selectItem (COMMA selectItem)*
      (INTO (TEMP | TEMPORARY | UNLOGGED)? TABLE? intoTarget=qualifiedName)?
      (FROM tableReferenceList)?
      (WHERE where=expression)?
      (GROUP BY groupingElement (COMMA groupingElement)*)?
      (HAVING having=expression)?
      (WINDOW windowDefinition (COMMA windowDefinition)*)?
    ;

selectItem
    : (qualifiedName DOT)? ASTERISK                                                                          #selectAll
    | expression (AS? alias=identifier)?                                                                     #selectSingle
    ;

groupingElement
    : GROUPING SETS LPAREN groupingSet (COMMA groupingSet)* RPAREN
    | (ROLLUP | CUBE) LPAREN expressionList? RPAREN
    | expression
    ;

groupingSet
    : LPAREN expressionList? RPAREN
    | expression
    ;

windowDefinition
    : identifier AS LPAREN windowSpec RPAREN
    ;

sortItem
    : expression (ASC | DESC)? (NULLS (FIRST | LAST))?
    ;

// ===================== FROM & JOIN =====================

tableReferenceList
    : tableReference (COMMA tableReference)*
    ;

tableReference
    : tablePrimary                                                                                           #tableRefDefault
    | left=tableReference
      ( CROSS JOIN right=tablePrimary
      | NATURAL? joinType? JOIN right=tablePrimary joinCriteria?
      )                                                                                                      #joinRelation
    ;

joinType
    : INNER
    | LEFT OUTER?
    | RIGHT OUTER?
    | FULL OUTER?
    ;

joinCriteria
    : ON expression                                                                                          #joinOnCriteria
    | USING LPAREN columnList RPAREN                                                                         #joinUsingCriteria
    ;

tablePrimary
    : ONLY? qualifiedName (AS? alias=identifier (LPAREN columnList RPAREN)?)?                                #tableNamePrimary
    | LATERAL? LPAREN query RPAREN (AS? alias=identifier (LPAREN columnList RPAREN)?)?                       #subqueryPrimary
    | LATERAL? UNNEST LPAREN expressionList RPAREN (WITH ORDINALITY)?
      (AS? alias=identifier (LPAREN columnList RPAREN)?)?                                                    #unnestPrimary
    | LATERAL? qualifiedName LPAREN expressionList? RPAREN (WITH ORDINALITY)?
      (AS? alias=identifier (LPAREN columnList RPAREN)?)?                                                    #tableFunctionPrimary
    | LPAREN tableReferenceList RPAREN                                                                       #parenthesizedTablePrimary
    ;

// ===================== Expressions =====================

expressionList
    : expression (COMMA expression)*
    ;

expression
    : booleanExpression
    ;

booleanExpression
    : NOT booleanExpression                                                                                  #logicalNot
    | predicated                                                                                             #predicatedExpr
    | left=booleanExpression AND right=booleanExpression                                                     #logicalAnd
    | left=booleanExpression OR right=booleanExpression                                                      #logicalOr
    ;

predicated
    : valueExpression predicate?
    ;

predicate
    : comparisonOperator valueExpression                                                                     #comparisonPredicate
    | comparisonOperator (ANY | SOME | ALL) LPAREN (query | expression) RPAREN                               #quantifiedComparisonPredicate
    | NOT? BETWEEN SYMMETRIC? lower=valueExpression AND upper=valueExpression                                #betweenPredicate
    | NOT? IN LPAREN query RPAREN                                                                            #inSubqueryPredicate
    | NOT? IN LPAREN expressionList RPAREN                                                                   #inListPredicate
    | NOT? (LIKE | ILIKE | SIMILAR TO) pattern=valueExpression (ESCAPE escape=valueExpression)?              #likePredicate
    | IS NOT? (NULL | TRUE | FALSE | UNKNOWN)                                                                #isNullOrBoolPredicate
    | IS NOT? DISTINCT FROM valueExpression                                                                  #isDistinctFromPredicate
    | (ISNULL | NOTNULL)                                                                                     #pgNullPredicate
    ;

comparisonOperator
    : EQ | NEQ | LT | LTE | GT | GTE
    ;

valueExpression
    : primaryExpression                                                                                      #valuePrimary
    | valueExpression DOUBLE_COLON dataType                                                                  #typeCastExpr
    | valueExpression LBRACKET expression (COLON expression)? RBRACKET                                       #subscriptExpr
    | base=valueExpression DOT fieldName=identifier                                                          #dereferenceExpr
    | valueExpression AT TIME ZONE valueExpression                                                           #atTimeZoneExpr
    | valueExpression COLLATE qualifiedName                                                                  #collateExpr
    | operator=(PLUS | MINUS_OP | TILDE) valueExpression                                                     #unaryExpr
    | left=valueExpression CARET right=valueExpression                                                       #powerExpr
    | left=valueExpression operator=(ASTERISK | SLASH | PERCENT) right=valueExpression                       #multiplicativeExpr
    | left=valueExpression operator=(PLUS | MINUS_OP) right=valueExpression                                  #additiveExpr
    | left=valueExpression
      operator=(CONCAT | JSON_GET | JSON_GET_TEXT | JSON_PATH | JSON_PATH_TEXT | JSON_CONTAINS | JSON_CONTAINED
               | AMP | PIPE | HASH_OP | LSHIFT | RSHIFT | TILDE | REGEX_MATCH_CI | REGEX_NOT_MATCH | REGEX_NOT_MATCH_CI)
      right=valueExpression                                                                                  #otherBinaryExpr
    ;

primaryExpression
    : literal                                                                                                #literalExpr
    | CAST LPAREN expression AS dataType RPAREN                                                              #castExpr
    | EXTRACT LPAREN identifier FROM expression RPAREN                                                       #extractExpr
    | SUBSTRING LPAREN expression (FROM expression)? (FOR expression)? RPAREN                                #substringExpr
    | TRIM LPAREN (LEADING | TRAILING | BOTH)? expression? FROM expression RPAREN                            #trimExpr
    | POSITION LPAREN expression IN expression RPAREN                                                        #positionExpr
    | OVERLAY LPAREN expression PLACING expression FROM expression (FOR expression)? RPAREN                  #overlayExpr
    | CASE caseTarget=expression? whenClause+ (ELSE elseExpr=expression)? END                                #caseExpr
    | EXISTS LPAREN query RPAREN                                                                             #existsExpr
    | ARRAY LBRACKET expressionList? RBRACKET                                                                #arrayConstructorExpr
    | ARRAY LPAREN query RPAREN                                                                              #arraySubqueryExpr
    | functionName LPAREN ((ALL | DISTINCT)? expressionList? | ASTERISK)
      (ORDER BY sortItem (COMMA sortItem)*)? RPAREN
      (FILTER LPAREN WHERE filterExpr=expression RPAREN)?
      (WITHIN GROUP LPAREN ORDER BY sortItem (COMMA sortItem)* RPAREN)?
      (OVER (windowName=identifier | LPAREN windowSpec RPAREN))?                                             #functionCallExpr
    | LPAREN query RPAREN                                                                                    #scalarSubqueryExpr
    | LPAREN expression (COMMA expression)* RPAREN                                                           #parenthesizedOrRowExpr
    | identifier                                                                                             #columnRefExpr
    ;

whenClause
    : WHEN cond=expression THEN result=expression
    ;

windowSpec
    : (PARTITION BY expressionList)?
      (ORDER BY sortItem (COMMA sortItem)*)?
      windowFrame?
    ;

windowFrame
    : (ROWS | RANGE | GROUPS)
      ( frameBound
      | BETWEEN frameBound AND frameBound
      )
      (EXCLUDE (CURRENT ROW | GROUP | TIES | NO identifier))?
    ;

frameBound
    : UNBOUNDED (PRECEDING | FOLLOWING)
    | CURRENT ROW
    | expression (PRECEDING | FOLLOWING)
    ;

literal
    : NUMBER_LITERAL
    | STRING_LITERAL
    | DOLLAR_STRING
    | TRUE
    | FALSE
    | NULL
    | CURRENT_DATE
    | CURRENT_TIME (LPAREN NUMBER_LITERAL RPAREN)?
    | CURRENT_TIMESTAMP (LPAREN NUMBER_LITERAL RPAREN)?
    | CURRENT_USER
    | SESSION_USER
    | LOCALTIME (LPAREN NUMBER_LITERAL RPAREN)?
    | LOCALTIMESTAMP (LPAREN NUMBER_LITERAL RPAREN)?
    | SYSDATE
    | INTERVAL STRING_LITERAL intervalUnit? (TO intervalUnit)?
    | (DATE | TIME | TIMESTAMP | TIMESTAMPTZ | INT | INTEGER | BIGINT | NUMERIC | DECIMAL | VARCHAR | CHAR | BOOLEAN | BOOL | JSON | JSONB | UUID) STRING_LITERAL
    ;

intervalUnit
    : YEAR | MONTH | DAY | HOUR | MINUTE | SECOND
    ;

functionName
    : qualifiedName
    | LEFT
    | RIGHT
    ;

// ===================== Data Types =====================

dataType
    : baseDataType (LBRACKET NUMBER_LITERAL? RBRACKET)*
    ;

baseDataType
    : DOUBLE PRECISION
    | CHARACTER VARYING (LPAREN NUMBER_LITERAL RPAREN)?
    | (TIME | TIMESTAMP) (LPAREN NUMBER_LITERAL RPAREN)? ((WITH | WITHOUT) TIME ZONE)?
    | INTERVAL (YEAR | MONTH | DAY | HOUR | MINUTE | SECOND)? (TO (YEAR | MONTH | DAY | HOUR | MINUTE | SECOND))?
    | qualifiedName (LPAREN typeParam (COMMA typeParam)* RPAREN)?
    ;

typeParam
    : NUMBER_LITERAL
    | identifier
    ;

// ===================== Identifiers =====================

columnList
    : identifier (COMMA identifier)*
    ;

qualifiedName
    : identifier (DOT identifier)*
    ;

identifier
    : IDENTIFIER
    | DOUBLE_QUOTED_IDENTIFIER
    | nonReserved
    ;

nonReserved
    : ACTION | ADD | ALTER | ANALYZE | AT
    | BEGIN | BIGINT | BINARY | BIT | BLOB | BOOL | BOOLEAN | BOTH | BYTEA
    | CASCADE | CASCADED | CHAR | CHARACTER | CHECK | CLOB | COLLATE | COLUMN | COMMENT | COMMIT
    | COMPRESSION | CONFLICT | CONSTRAINT | CUBE | CURRENT | CURRENT_SCHEMA
    | DATA | DATABASE | DATE | DAY | DEC | DECIMAL | DELETE | DISTRIBUTE | DO | DOUBLE | DROP | DUPLICATE
    | ESCAPE | EXCLUDE | EXTRACT
    | FETCH | FILTER | FIRST | FLOAT | FLOAT4 | FLOAT8 | FOLLOWING
    | GLOBAL | GRANT | GROUPING | GROUPS
    | HASH | HOUR
    | IF | INCREMENTAL | INDEX | INSERT | INT | INT2 | INT4 | INT8 | INTEGER | INTERVAL
    | JSON | JSONB
    | KEY
    | LAST | LEADING | LESS | LIST | LOCAL | LOCKED
    | MATCHED | MATERIALIZED | MAXVALUE | MERGE | MINUTE | MONTH
    | NEXT | NO | NODE | NOTHING | NOWAIT | NULLS | NUMBER | NUMERIC | NVARCHAR | NVARCHAR2
    | OF | ONLY | OPTION | ORDINALITY | ORIENTATION | OVER | OVERLAY | OVERWRITE
    | PARTITION | PLACING | POSITION | PRECEDING | PRECISION | PRESERVE | PRIMARY
    | RANGE | REAL | RECURSIVE | REPLACE | REPLICATION | RESET | RESTRICT | RETURNING | REVOKE
    | ROLLBACK | ROLLUP | ROUNDROBIN | ROW | ROWS
    | SCHEMA | SEARCH_PATH | SECOND | SESSION | SET | SETS | SHARE | SIMILAR | SKIP_ | SMALLINT
    | START | SUBSTRING | SYMMETRIC
    | TABLESPACE | TEMP | TEMPORARY | TEXT | THAN | TIES | TIME | TIMESTAMP | TIMESTAMPTZ | TIMETZ
    | TINYINT | TRAILING | TRANSACTION | TRIM | TRUNCATE | TYPE
    | UNBOUNDED | UNLOGGED | UNNEST | UPDATE | USE | USER | UUID
    | VACUUM | VALUES | VARCHAR | VARCHAR2 | VARYING | VIEW
    | WITHIN | WITHOUT | WORK
    | YEAR
    | ZONE
    ;
