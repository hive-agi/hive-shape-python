(ns hive-shape-python.evidence-test
  "The Python tier's evidence entries, held to hive-shape's judgement.

   Golden + property + mutation over the annotation CALCULATION, then the two
   entries over `:py/node` values built by hand in CPython's own `ast`
   encoding (`astkind` names the class), so nothing here needs an
   interpreter: the entries walk the node a parse answer carries, and a
   hand-built node is the same data the bridge answers."
  (:require [clojure.test :refer [deftest is testing]]
            [clojure.test.check.generators :as gen]
            [hive-shape-python.descriptor :as d]
            [hive-shape-python.evidence :as ev]
            [hive-shape.lang.evidence :as evidence]
            [hive-test.trifecta :refer [deftrifecta]]))

(defn- name-node [id] {:astkind "Name" :id id})
(defn- sub [head slice] {:astkind "Subscript" :value (name-node head) :slice slice})
(defn- none [] {:astkind "Constant" :value nil})
(defn- bit-or [l r] {:astkind "BinOp" :op {:astkind "BitOr"} :left l :right r})

(def ^:private gen-annotation
  (gen/one-of [(gen/fmap name-node (gen/elements ["int" "bool" "float" "str" "bytes" "Widget" "Any"]))
               (gen/fmap #(sub "list" (name-node %)) (gen/elements ["int" "str" "Widget"]))
               (gen/fmap #(sub "Optional" (name-node %)) (gen/elements ["int" "bool"]))
               (gen/fmap #(bit-or (name-node %) (none)) (gen/elements ["int" "str"]))
               (gen/fmap #(sub "tuple" {:astkind "Tuple" :elts [(name-node %) (name-node "int")]}) (gen/elements ["str" "float"]))
               (gen/return {:astkind "Attribute" :value (name-node "np") :attr "ndarray"})]))

(deftrifecta annotation-schema-trifecta hive-shape-python.evidence/annotation-schema
  {:golden-path "test/golden/edn/evidence-annotation-schema.edn"
   :cases {:int (name-node "int")
           :bool (name-node "bool")
           :float (name-node "float")
           :str (name-node "str")
           :unknown-name (name-node "Widget")
           :list (sub "list" (name-node "int"))
           :typing-list (sub "List" (name-node "str"))
           :list-of-unknown (sub "list" (name-node "Widget"))
           :optional (sub "Optional" (name-node "int"))
           :pipe-none (bit-or (name-node "int") (none))
           :none-pipe (bit-or (none) (name-node "bool"))
           :pipe-union (bit-or (name-node "int") (name-node "str"))
           :tuple (sub "tuple" {:astkind "Tuple" :elts [(name-node "int") (name-node "str")]})
           :attribute {:astkind "Attribute" :value (name-node "np") :attr "ndarray"}
           :not-a-node "int"}
   :gen gen-annotation
   :num-tests 150
   :mutations [["always-int" (fn [_] {:schema :int :unmapped []})]
               ["names-only" (fn [n] (if (= "Name" (:astkind n)) (ev/annotation-schema n) {:schema :any :unmapped []}))]
               ["container-loses-element" (fn [n] (let [r (ev/annotation-schema n)] (if (vector? (:schema r)) (assoc r :unmapped []) r)))]
               ["pipe-is-union" (fn [n] (if (= "BinOp" (:astkind n)) {:schema :any :unmapped [(ev/spell n)]} (ev/annotation-schema n)))]]})

(defn- arg [n ann] {:astkind "arg" :arg n :annotation ann})
(defn- args [& as] {:astkind "arguments" :posonlyargs [] :args (vec as) :vararg nil :kwonlyargs [] :kw-defaults [] :kwarg nil :defaults []})
(defn- ret [v] {:astkind "Return" :value v})
(defn- binop [op l r] {:astkind "BinOp" :op {:astkind op} :left l :right r})
(defn- cmp [op l r] {:astkind "Compare" :left l :ops [{:astkind op}] :comparators [r]})
(defn- const [v] {:astkind "Constant" :value v})
(defn- def-node [name as returns body]
  {:py/kind :FunctionDef :py/name name
   :py/node {:astkind "FunctionDef" :name name :args as :returns returns :body body :decorator-list []}})

(def ^:private add
  (def-node "add" (args (arg "a" (name-node "int")) (arg "b" (name-node "int"))) (name-node "int")
            [(ret (binop "Add" (name-node "a") (name-node "b")))]))

(deftest contract-and-lower-over-add
  (is (= {:schema [:=> [:cat :int :int] :int] :unmapped [] :arity 2} (ev/contract add)))
  (is (= {:name 'add :params '[a b] :body '(+ a b)} (ev/lower add)))
  (is (= '[(malli.core/=> add [:=> [:cat :int :int] :int])
           (ansatz.core/defn add [a b] (+ a b))]
         (:forms (evidence/lift d/descriptor add)))))

(deftest the-fragment
  (testing "if with a trailing return, if/else, and a conditional expression"
    (let [c (cmp "Lt" (name-node "a") (name-node "b"))
          two-args (args (arg "a" (name-node "int")) (arg "b" (name-node "int")))]
      (is (= '(if (< a b) a b)
             (:body (ev/lower (def-node "m" two-args (name-node "int")
                                        [{:astkind "If" :test c :body [(ret (name-node "a"))] :orelse []} (ret (name-node "b"))])))))
      (is (= '(if (< a b) a b)
             (:body (ev/lower (def-node "m" two-args (name-node "int")
                                        [{:astkind "If" :test c :body [(ret (name-node "a"))] :orelse [(ret (name-node "b"))]}])))))
      (is (= '(if (< a b) a b)
             (:body (ev/lower (def-node "m" two-args (name-node "int")
                                        [(ret {:astkind "IfExp" :test c :body (name-node "a") :orelse (name-node "b")})])))))))
  (testing "recursion, floor division and modulo"
    (let [f (def-node "fact" (args (arg "n" (name-node "int"))) (name-node "int")
                      [{:astkind "If" :test (cmp "Eq" (name-node "n") (const 0)) :body [(ret (const 1))] :orelse []}
                       (ret (binop "Mult" (name-node "n") {:astkind "Call" :func (name-node "fact") :args [(binop "Sub" (name-node "n") (const 1))] :keywords []}))])]
      (is (= '(if (== n 0) 1 (* n (fact (- n 1)))) (:body (ev/lower f))))
      (is (evidence/provable? d/descriptor f)))
    (is (= '(rem (quot a 2) 3)
           (:body (ev/lower (def-node "g" (args (arg "a" (name-node "int"))) (name-node "int")
                                      [(ret (binop "Mod" (binop "FloorDiv" (name-node "a") (const 2)) (const 3)))])))))))

(deftest refusals-are-named
  (testing "an unannotated def has NO contract, not an :any one"
    (let [u (def-node "u" (args (arg "a" nil) (arg "b" nil)) nil [(ret (binop "Add" (name-node "a") (name-node "b")))])]
      (is (nil? (ev/contract u)))
      (is (= {:name 'u :params '[a b] :body '(+ a b)} (ev/lower u)) "the body still lowers; only the contract is absent")
      (is (= [:no-contract] (:reasons (evidence/provable d/descriptor u))))))
  (testing "a partially annotated def has no contract either"
    (is (nil? (ev/contract (def-node "p" (args (arg "a" (name-node "int")) (arg "b" nil)) (name-node "int") [])))))
  (testing "a receiver, a default and a star parameter refuse by :parameter-form"
    (let [m (def-node "m" (args (arg "self" nil) (arg "n" (name-node "int"))) (name-node "int") [(ret (name-node "n"))])]
      (is (nil? (ev/contract m)))
      (is (= :parameter-form (:construct (ev/lower m)))))
    (is (= :parameter-form (:construct (ev/lower (def-node "d" (assoc (args (arg "n" (name-node "int"))) :defaults [(const 1)]) (name-node "int") [(ret (name-node "n"))]))))))
  (testing "a string body is outside the fragment"
    (let [g (def-node "greet" (args (arg "name" (name-node "str"))) (name-node "str")
                      [(ret (binop "Add" (const "hello ") (name-node "name")))])]
      (is (= {:schema [:=> [:cat :string] :string] :unmapped [] :arity 1} (ev/contract g)))
      (is (= :non-integer-literal (:construct (ev/lower g))))))
  (testing "true division and inequality reach the kernel's own refusals"
    (is (= [:ratio-division] (:reasons (evidence/provable d/descriptor (def-node "h" (args (arg "a" (name-node "int"))) (name-node "int") [(ret (binop "Div" (name-node "a") (const 2)))])))))
    (is (= [:inequality] (:reasons (evidence/provable d/descriptor (def-node "h" (args (arg "a" (name-node "int"))) (name-node "bool") [(ret (cmp "NotEq" (name-node "a") (const 2)))]))))))
  (testing "a call of another function, a chained comparison, a docstring"
    (is (= :foreign-call (:construct (ev/lower (def-node "f" (args (arg "a" (name-node "int"))) (name-node "int") [(ret {:astkind "Call" :func (name-node "helper") :args [(name-node "a")] :keywords []})])))))
    (is (= :chained-comparison (:construct (ev/lower (def-node "f" (args (arg "a" (name-node "int"))) (name-node "bool") [(ret {:astkind "Compare" :left (const 0) :ops [{:astkind "Lt"} {:astkind "Lt"}] :comparators [(name-node "a") (const 9)]})])))))
    (is (= :expr (:construct (ev/lower (def-node "f" (args (arg "a" (name-node "int"))) (name-node "int") [{:astkind "Expr" :value (const "doc")} (ret (name-node "a"))]))))))
  (testing "not a def"
    (is (nil? (ev/contract {:py/kind :ClassDef :py/node {:astkind "ClassDef" :name "C"}})))
    (is (= :not-a-function (:construct (ev/lower {:py/kind :ClassDef :py/node {:astkind "ClassDef" :name "C"}}))))
    (is (nil? (ev/contract {:py/kind :AsyncFunctionDef :py/node {:astkind "AsyncFunctionDef" :name "a" :args (args) :returns (name-node "int") :body []}})))))
