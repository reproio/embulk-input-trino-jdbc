# Trino input plugin for Embulk

Trino input plugin for Embulk loads records from Trino using trino-jdbc.

## Overview

* **Plugin type**: input
* **Resume supported**: yes

## How to install

```
java -jar /path/to/embulk.jar install com.reproio.embulk:embulk-input-trino-jdbc:<version>
```

or

```
java -jar /path/to/embulk.jar gem install embulk-input-trino-jdbc
```

## Configuration

- **host**: database host name (string, required)
- **port**: database port number (integer, default: 8080)
- **user**: database login user name (string, required)
- **password**: database login password (string, default: "")
- **catalog**: database catalog (string, default: "")
- **schema**: database schema (string, default: "")
- **source**: Trino query source. Resource group selectors can match it with `source`. It must consist of printable ASCII characters and must not be empty or start or end with a space, because it is sent in an HTTP header. See [Limiting concurrency with resource groups](#limiting-concurrency-with-resource-groups) (string, default: the driver's default)
- **client_tags**: Trino client tags. Resource group selectors can match them with `clientTags`. A tag must consist of printable ASCII characters and must not be empty, contain `,`, or start or end with a space (array of strings, default: [])
- If you write SQL directly,
  - **query**: SQL to run (string)
  - **use_raw_query_with_incremental**: If true, you can write optimized query using prepared statement by yourself. See [Use incremental loading with raw query](#use-incremental-loading-with-raw-query) for more detail (boolean, default: false)
- If **query** is not set,
  - **table**: destination table name (string, required)
  - **select**: expression of select (e.g. `id, created_at`) (string, default: "*")
  - **where**: WHERE condition to filter the rows (string, default: no-condition)
  - **order_by**: expression of ORDER BY to sort rows (e.g. `created_at DESC, id ASC`) (string, default: not sorted)
- **fetch_rows**: number of rows to fetch one time (integer, default: 10000)
  - If this value is set to > 1:
    - It uses a server-side prepared statement and fetches rows by chunks.
    - Internally, `useCursorFetch=true` is enabled and `java.sql.Statement.setFetchSize` is set to the configured value.
  - If this value is set to 1:
    - It uses a client-side built statement and fetches rows one by one.
    - Internally, `useCursorFetch=false` is used and `java.sql.Statement.setFetchSize` is set to Integer.MIN_VALUE.
  - If this value is set to -1:
    - It uses a client-side built statement and fetches all rows at once. This may cause OutOfMemoryError.
    - Internally, `useCursorFetch=false` is used and `java.sql.Statement.setFetchSize` is not set.
- **connect_timeout**: timeout for socket connect. 0 means no timeout. (integer (seconds), default: 300)
- **socket_timeout**: timeout on network socket operations. 0 means no timeout. It is also sent to Trino as the `query_max_run_time` session property, which includes the time a query waits in a resource group queue. (integer (seconds), default: 1800)
- **ssl**: **Not implemented**. ~~use SSL to connect to the database (string, default: `disable`. `enable` uses SSL without server-side validation nor verify checks the certificate. For compatibility reasons, `true` behaves as `enable` and `false` behaves as `disable`.)~~
- **options**: extra JDBC properties passed to the Trino JDBC driver as connection properties (hash, default: {})
  - Keys must be [Trino JDBC parameters](https://trino.io/docs/current/client/jdbc.html#parameter-reference). The driver fails to connect with `Unrecognized connection property` otherwise.
  - `user` always overrides `user` here because it has a default. If `password`, `source`, or `client_tags` is set, it overrides `password`, `source`, or `clientTags` here, respectively.
  - Versions up to 0.2.0 ignored this option.
- **incremental**: if true, enables incremental loading. See next section for details (boolean, default: false)
- **incremental_columns**: column names for incremental loading (array of strings, default: use primary keys). Columns of integer types, string types, `datetime` and `timestamp` are supported.
- **last_record**: values of the last record for incremental loading (array of objects, default: load all records)
- **default_timezone**: If the sql type of a column is `date`/`time`/`datetime` and the embulk type is `string`, column values are formatted int this default_timezone. You can overwrite timezone for each columns using column_options option. (string, default: `UTC`)
- **default_column_options**: advanced: column_options for each JDBC type as default. key-value pairs where key is a JDBC type (e.g. 'DATE', 'BIGINT') and value is same as column_options's value.
- **column_options**: advanced: key-value pairs where key is a column name and value is options for the column.
  - **value_type**: embulk get values from database as this value_type. Typically, the value_type determines `getXXX` method of `java.sql.PreparedStatement`.
  (string, default: depends on the sql type of the column. Available values options are: `long`, `double`, `float`, `decimal`, `boolean`, `string`, `json`, `date`, `time`, `timestamp`)
  - **type**: Column values are converted to this embulk type.
  Available values options are: `boolean`, `long`, `double`, `string`, `json`, `timestamp`).
  By default, the embulk type is determined according to the sql type of the column (or value_type if specified).
  - **timestamp_format**: If the sql type of the column is `date`/`time`/`datetime` and the embulk type is `string`, column values are formatted by this timestamp_format. And if the embulk type is `timestamp`, this timestamp_format may be used in the output plugin. For example, stdout plugin use the timestamp_format, but *csv formatter plugin doesn't use*. (string, default : `%Y-%m-%d` for `date`, `%H:%M:%S` for `time`, `%Y-%m-%d %H:%M:%S` for `timestamp`)
  - **timezone**: If the sql type of the column is `date`/`time`/`datetime` and the embulk type is `string`, column values are formatted in this timezone.
(string, value of default_timezone option is used by default)
- **before_setup**: if set, this SQL will be executed before setup. You can prepare table for input by this option.
- **before_select**: if set, this SQL will be executed before the SELECT query in the same transaction.
- **after_select**: if set, this SQL will be executed after the SELECT query in the same transaction.

## Incremental loading

See sub projects of [embulk-input-jdbc](https://github.com/embulk/embulk-input-jdbc/tree/master) such as embulk-input-mysql.

## Limiting concurrency with resource groups

[Trino resource groups](https://trino.io/docs/current/admin/resource-groups.html) can limit the number of queries that run at the same time.
Set `source` and `client_tags` so that selectors can tell the queries from Embulk apart.

For example, to run at most 10 queries from Embulk in total and at most 2 queries per job, set the source per job:

```yaml
in:
  type: trino-jdbc
  source: embulk-job-123
  client_tags: [heavy]
  # ...
```

and add resource groups and a selector like these to your resource group configuration.
A named group in the `source` regular expression can be used in the group name, so a subgroup is created for each job.
Keep the groups and selectors for other queries: a query that matches no selector is rejected.

```json
{
  "rootGroups": [
    {
      "name": "embulk",
      "softMemoryLimit": "50%",
      "hardConcurrencyLimit": 10,
      "maxQueued": 1000,
      "subGroups": [
        {
          "name": "job-${id}",
          "softMemoryLimit": "10%",
          "hardConcurrencyLimit": 2,
          "maxQueued": 100
        }
      ]
    }
  ],
  "selectors": [
    {
      "source": "embulk-job-(?<id>.+)",
      "group": "embulk.job-${id}"
    }
  ]
}
```

Client tags cannot be used in group names. Use them to route a fixed set of categories, e.g. `"clientTags": ["heavy"]`, to a dedicated group.

Raise `socket_timeout` when you limit concurrency.
The plugin sends `socket_timeout` as the `query_max_run_time` session property, and Trino counts the time a query waits in the queue against it.
For example, with the default of 1800 seconds, a query that waits 20 minutes in the queue and then runs for 11 minutes fails with `EXCEEDED_TIME_LIMIT`.
Set `socket_timeout` to cover both the longest expected wait and the run time.

To keep a limit on the time a query actually runs, also set `query_max_execution_time`, which does not include the queue wait, with `sessionProperties` in `options`:

```yaml
in:
  type: trino-jdbc
  # Limits the time from when the query is created, including the queue wait.
  socket_timeout: 7200
  options:
    # Limits only the time the query runs.
    sessionProperties: "query_max_execution_time:30m"
  # ...
```

## Build

```console
$ ./gradlew build
```

Integration tests run Trino with Testcontainers, so they need Docker:

```console
$ ./gradlew integrationTest
```

## Release

```console
$ ./gradlew publish
```

Set OTP if you need:
```
$ env GEM_HOST_OTP_CODE=XXXXXX ./gradlew publish
```

or customize your default API key on rubygems.org.

## Local Development

Copy Maven dependencies to `$HOME/.m2/repository`.

```
$ ./gradlew cacheToMavenLocal
$ ./gradlew publishToMavenLocal
```

Create `$HOME/.embulk/embulk.properties`.

```
m2_repo=<path to .m2/repository>
jruby=file://<path to jruby.jar>
plugins.input.trino-jdbc=maven:com.reproio.embulk:trino-jdbc:<version>
```

