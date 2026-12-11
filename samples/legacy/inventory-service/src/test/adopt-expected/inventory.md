# Adoption report

adopt-version: 1

| Input | Value |
| --- | --- |
| module-id | inventory |
| api-package | io\.github\.rey5137\.topolith\.samples\.inventory\.api |
| classes | ${count} |
| resources | ${count} |
| migrations | 2 |
| unreadable | \[\] |

## Diagnostics

| Field | Value |
| --- | --- |
| diagnostics | \[\] |

## Steps

### 1. Library and runner

| Field | Value |
| --- | --- |
| status | TODO |

| Finding | Value |
| --- | --- |
| kind | library\-and\-runner |
| evidence.module | inventory\-module |
| evidence.runner | inventory\-service |
| evidence.api | inventory\-api |
| evidence.class | io\.github\.rey5137\.topolith\.samples\.inventory\.InventoryApplication |
| message | Split the Boot application into the Topolith reactor layout\. |
| fix | Put contracts from io\.github\.rey5137\.topolith\.samples\.inventory\.api in inventory\-api, the implementation in inventory\-module without Boot repackage, and the main class in inventory\-service with Boot repackage\. |

### 2. Descriptor

| Field | Value |
| --- | --- |
| status | TODO |

| Finding | Value |
| --- | --- |
| kind | descriptor |
| evidence.package | io\.github\.rey5137\.topolith\.samples\.inventory |
| evidence.processor-option | \-Atopolith\.apiVersion |
| message | The root package declaration and the processor API version are missing\. |
| fix | Declare @TopolithModule for inventory in io\.github\.rey5137\.topolith\.samples\.inventory and set \-Atopolith\.apiVersion=&lt;version&gt;\. |

### 3. Configuration

| Field | Value |
| --- | --- |
| status | TODO |

| Finding | Value |
| --- | --- |
| kind | application\-config |
| evidence.file | application\.yml |
| evidence.key | inventory\.default\-quantity |
| evidence.target | config/modules/inventory\.yml |
| message | The library configures inventory\.default\-quantity\. |
| fix | Move the setting to config/modules/inventory\.yml\. |

| Finding | Value |
| --- | --- |
| kind | application\-config |
| evidence.file | application\.yml |
| evidence.key | inventory\.maximum\-quantity |
| evidence.target | config/modules/inventory\.yml |
| message | The library configures inventory\.maximum\-quantity\. |
| fix | Move the setting to config/modules/inventory\.yml\. |

| Finding | Value |
| --- | --- |
| kind | application\-config |
| evidence.file | application\.yml |
| evidence.key | server\.port |
| evidence.target | config/inventory\-service/ |
| message | The library configures server\.port\. |
| fix | Move the setting to config/inventory\-service/\. |

| Finding | Value |
| --- | --- |
| kind | application\-config |
| evidence.file | application\.yml |
| evidence.key | spring\.datasource\.url |
| evidence.target | config/inventory\-service/ |
| message | The library configures spring\.datasource\.url\. |
| fix | Move the setting to config/inventory\-service/\. |

| Finding | Value |
| --- | --- |
| kind | application\-config |
| evidence.file | application\.yml |
| evidence.key | spring\.datasource\.username |
| evidence.target | config/inventory\-service/ |
| message | The library configures spring\.datasource\.username\. |
| fix | Move the setting to config/inventory\-service/\. |

| Finding | Value |
| --- | --- |
| kind | application\-config |
| evidence.file | application\.yml |
| evidence.key | spring\.jackson\.deserialization\.accept\-float\-as\-int |
| evidence.target | config/inventory\-service/ |
| message | The library configures spring\.jackson\.deserialization\.accept\-float\-as\-int\. |
| fix | Move the setting to config/inventory\-service/\. |

### 4. Persistence

| Field | Value |
| --- | --- |
| status | TODO |

| Finding | Value |
| --- | --- |
| kind | persistence\-bean |
| evidence.bean | dataSource |
| evidence.type | javax\.sql\.DataSource |
| evidence.class | io\.github\.rey5137\.topolith\.samples\.inventory\.InventoryDataSource |
| message | Persistence bean 'dataSource' is a default candidate\. |
| fix | Set @Bean\(defaultCandidate = false\), rename the bean to 'inventoryDataSource', and inject it by that qualifier\. |

### 5. Migrations

| Field | Value |
| --- | --- |
| status | TODO |

| Finding | Value |
| --- | --- |
| kind | migration\-history |
| evidence.tool | flyway |
| evidence.path | db/migration/V1\_\_create\_items\.sql |
| evidence.history-table | flyway\_schema\_history |
| message | Copy the existing flyway history\. |
| fix | Move under db/modules/inventory\. Run the history SQL once per existing database before the first deploy with the move and before starting the module runner\. A rerun fails if the new tables already exist\. |

| Finding | Value |
| --- | --- |
| kind | migration\-history |
| evidence.tool | flyway |
| evidence.path | db/migration/V2\_\_add\_quantity\.sql |
| evidence.history-table | flyway\_schema\_history |
| message | Copy the existing flyway history\. |
| fix | Move under db/modules/inventory\. Run the history SQL once per existing database before the first deploy with the move and before starting the module runner\. A rerun fails if the new tables already exist\. |

### 6. Path prefix

| Field | Value |
| --- | --- |
| status | TODO |

| Finding | Value |
| --- | --- |
| kind | handler\-mapping |
| evidence.class | io\.github\.rey5137\.topolith\.samples\.inventory\.ItemController |
| evidence.member | create\(Lio/github/rey5137/topolith/samples/inventory/api/CreateItem;\) |
| evidence.path | /items |
| evidence.adopted-path | /inventory/items |
| message | Handler mapping /items becomes /inventory/items\. |
| fix | Implement a contract in io\.github\.rey5137\.topolith\.samples\.inventory\.api\. |

| Finding | Value |
| --- | --- |
| kind | handler\-mapping |
| evidence.class | io\.github\.rey5137\.topolith\.samples\.inventory\.ItemController |
| evidence.member | get\(Ljava/lang/String;\) |
| evidence.path | /items/\{id\} |
| evidence.adopted-path | /inventory/items/\{id\} |
| message | Handler mapping /items/\{id\} becomes /inventory/items/\{id\}\. |
| fix | Implement a contract in io\.github\.rey5137\.topolith\.samples\.inventory\.api\. |

| Finding | Value |
| --- | --- |
| kind | handler\-mapping |
| evidence.class | io\.github\.rey5137\.topolith\.samples\.inventory\.ItemController |
| evidence.member | list\(\) |
| evidence.path | /items |
| evidence.adopted-path | /inventory/items |
| message | Handler mapping /items becomes /inventory/items\. |
| fix | Implement a contract in io\.github\.rey5137\.topolith\.samples\.inventory\.api\. |

### 7. Boot version

| Field | Value |
| --- | --- |
| status | DONE |
| findings | \[\] |

