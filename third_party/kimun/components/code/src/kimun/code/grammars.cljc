(ns kimun.code.grammars
  "The declarative tables of the code grammars the tree-sitter pod parses, one
   per grammar, read by the generic adapter `kimun.code.anchors`
   (SLDB_1/sala/2026-12-02-migracion-kimun/como-funciona.md §4 point 1). A table
   is data only: the AST node types and fields of the grammar, never code.

   Keys of a table:
   - `:id`          the language id (a keyword, unique in a registry);
   - `:grammar`     the name `kimun.kernel.ports.treesitter/parse-lang` takes;
   - `:extensions`  the file extensions (lower case, without the dot) it accepts;
   - `:wrappers`    node type → how the wrapped definition is found:
                    `{:field f}` (the child in field `f`) or `{:child-types #{t …}}`
                    (the only named child of one of those types). The wrapper's
                    span (decorators, `export`, `const`) is the definition's text;
   - `:definitions` node type → `{:kind k :name name-rule :body body-rule
                    :when [field #{type …}]}`: `:kind` names what it is
                    (`:class`, `:function`, `:method`, `:table`, …); `:name`
                    is `{:field f}` (default `{:field \"name\"}`) or
                    `{:child-type t}` (the text of the first named child of type
                    `t`); `:body` (only for containers) is where its members
                    are, `{:field f}` or `{:child-type t}`; `:when` keeps the node
                    only when its child in `field` is of one of the types;
   - `:member-kinds` `{container-kind {kind member-kind}}`: a `:function`
                    directly in a `:class` is a `:method`;
   - `:signature`   the fields whose end closes the signature, in order (the
                    signature is the text from the name to the end of the last
                    one present, whitespace collapsed); absent: no signature;
   - `:docstring`   `{:strategy :first-string}` (the first statement of the body
                    is a string, Python) or `{:strategy :leading-comment
                    :types #{t …} :prefixes [p …]}` (the comments right above,
                    those starting with a prefix: JSDoc `/**`, SQL `--`);
   - `:imports`     node type → `{:fields [f …]}`: the module names an import
                    names (an aliased name gives its `name`; quotes are dropped);
   - `:string-types` the node types whose text is a string literal.

   Pure data; requires nothing.")

(def python
  "Python 3 (`tree-sitter-python`)."
  {:id :python
   :grammar "python"
   :extensions #{"py" "pyi"}
   :wrappers {"decorated_definition" {:field "definition"}}
   :definitions {"class_definition" {:kind :class :body {:field "body"}}
                 "function_definition" {:kind :function :body {:field "body"}}}
   :member-kinds {:class {:function :method}}
   :signature ["parameters" "return_type"]
   :docstring {:strategy :first-string}
   :imports {"import_statement" {:fields ["name"]}
             "import_from_statement" {:fields ["module_name"]}
             "future_import_statement" {:fields []}}
   :string-types #{"string" "concatenated_string"}})

(def ^:private js-function-values
  #{"arrow_function" "function_expression" "function" "generator_function"})

(def javascript
  "JavaScript, JSX included (`tree-sitter-javascript`)."
  {:id :javascript
   :grammar "javascript"
   :extensions #{"js" "mjs" "cjs" "jsx"}
   :wrappers {"export_statement" {:field "declaration"}
              "lexical_declaration" {:child-types #{"variable_declarator"}}
              "variable_declaration" {:child-types #{"variable_declarator"}}}
   :definitions {"class_declaration" {:kind :class :body {:field "body"}}
                 "function_declaration" {:kind :function :body {:field "body"}}
                 "generator_function_declaration" {:kind :function :body {:field "body"}}
                 "method_definition" {:kind :method :body {:field "body"}}
                 "variable_declarator" {:kind :function :when ["value" js-function-values]}}
   :signature ["parameters" "return_type"]
   :docstring {:strategy :leading-comment :types #{"comment"} :prefixes ["/**"]}
   :imports {"import_statement" {:fields ["source"]}}
   :string-types #{"string" "template_string"}})

(def typescript
  "TypeScript (`tree-sitter-typescript`, grammar `typescript`)."
  (-> javascript
      (assoc :id :typescript :grammar "typescript" :extensions #{"ts" "mts" "cts"})
      (update :definitions merge
              {"abstract_class_declaration" {:kind :class :body {:field "body"}}
               "interface_declaration" {:kind :interface}
               "type_alias_declaration" {:kind :type}
               "enum_declaration" {:kind :enum}
               "function_signature" {:kind :function}
               "abstract_method_signature" {:kind :method}})))

(def tsx
  "TSX (`tree-sitter-typescript`, grammar `tsx`)."
  (assoc typescript :id :tsx :grammar "tsx" :extensions #{"tsx"}))

(def sql
  "SQL (`tree-sitter-sequel`): tables with their columns, views, functions, indexes."
  {:id :sql
   :grammar "sql"
   :extensions #{"sql"}
   :wrappers {"statement" {:child-types #{"create_table" "create_view" "create_function"
                                          "create_index" "create_type"}}}
   :definitions {"create_table" {:kind :table :name {:child-type "object_reference"}
                                 :body {:child-type "column_definitions"}}
                 "column_definition" {:kind :column}
                 "create_view" {:kind :view :name {:child-type "object_reference"}}
                 "create_function" {:kind :function :name {:child-type "object_reference"}}
                 "create_type" {:kind :type :name {:child-type "object_reference"}}
                 "create_index" {:kind :index :name {:child-type "identifier"}}}
   :docstring {:strategy :leading-comment :types #{"comment"} :prefixes ["--"]}
   :string-types #{"literal"}})

(def all
  "Every grammar table, in registry order."
  [python javascript typescript tsx sql])
