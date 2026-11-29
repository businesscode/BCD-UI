/*
  Copyright 2010-2025 BusinessCode GmbH, Germany

  Licensed under the Apache License, Version 2.0 (the "License");
  you may not use this file except in compliance with the License.
  You may obtain a copy of the License at

  http://www.apache.org/licenses/LICENSE-2.0

  Unless required by applicable law or agreed to in writing, software
  distributed under the License is distributed on an "AS IS" BASIS,
  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
  See the License for the specific language governing permissions and
  limitations under the License.
*/
"use strict";

/**
 * An AutoModel is an easy way for loading data from a BindingSet in many cases, using `$guiStatus/guiStatus:Status/f:Filter` per default.
 * At minimum just provide the BindingSet id and a list of bRefs.
 * To trigger a data re-load, prefer `args.isAutoRefresh` to whatch for changed f:Filters instead of `execute(true)`.
 * @extends bcdui.core.SimpleModel
 */
bcdui.core.AutoModel = class extends bcdui.core.SimpleModel
{
  /**
   * @param {Object} args The parameter map contains the following properties. Most parameters only apply when using default wrq-stylesheet.
   * @param {string}                  args.bindingSetId                   - Id of BindingSet to read from.
   * @param {string}                  args.bRefs                          - Space separated list of bRefs to be loaded, also defines the order of columns.
   * @param {string}                  [args.filterBRefs]                  - Space separated list of bRefs to be used from `$guiStatus/guiStatus:Status/f:Filter`, default is all. 
   * @param {string}                  [args.orderByBRefs]                 - Space separated list of bRefs that will be used to order the data. This ordering has a higher priority over possible auto ordering by useCaptions or isDistinct. A minus(-) sign at the end indicates descending sorting.
   * @param {string}                  [args.initialFilterBRefs]           - Space separated list of bRefs in `$guiStatus/guiStatus:Status/f:Filter` to be used as filters for very first request only. Filters are ignored for later requests or for isAutoRefresh=true.
   * @param {string}                  [args.mandatoryFilterBRefsSubset]   - Space separated subset of bRefs, all of which need a filter value before the AutoModel gets data rows. Until then, the AutoModel still becomes ready, requesting only the header (column metadata) but no data. Useful if the user needs to make selections first or you want to enforce a specific filter.
   * @param {boolean}                 [args.isDistinct=false]             - If true, a group-by across all columns is generated. Parameter .groupByBRefs is ignored in this case.
   * @param {boolean}                 [args.useCaptions=false]            - If true, @bRef+'_caption' will be used as bRef for the caption.
   * @param {modelXPath}              [args.additionalFilterXPath]        - Allows using additional filters (not part of `$guiStatus/guiStatus:Status/f:Filter`). The given xPath needs to point to the filter expression itself (f:And or f:Expression), not to for example f:Filter.
   * @param {modelXPath}              [args.additionalPassiveFilterXPath] - Allows using additional filters (not part of `$guiStatus/guiStatus:Status/f:Filter`), unlike 'additionalFilterXPath', this xPath is not monitored for changes.
   * @param {number}                  [args.maxRows]                      - Optional, limits the request to n rows. Use distinct if you need a certain order.
   *
   * @param {string}                  [args.id]                           - Optional, a globally unique id for use in declarative contexts
   * @param {boolean}                 [args.isAutoRefresh=false]          - If true, will reload data when (filterBRefs in) `$guiStatus/guiStatus:Status/f:Filter` or any of additionalFilterXPath changes but not additionalPassiveFilterXPath
   *
   * @param {Object}                  [args.reqDocParameters]             - Optional parameters for a custom request document builder.
   * @param {Array<string>}           [args.reqDocChain=['wrs/requestDocumentBuilder.xslt']] - Optional custom chain for request document builder.
   * @param {bcdui.core.DataProvider} [args.statusModel=bcdui.wkModels.guiStatus] - the status model to resolve .filterBRefs against
   * @param {bcdui.core.DataProvider} [args.statusModelEstablished]       - the established status model to provide to ModelWrapper creating request document as 'statusModelEstablished' parameter
   * @param {string}                  [args.groupByBRefs]                 - Space separated list of bRefs for grouping. Is not effective when using .isDistinct=true parameter.   
   * @param {DomDocument|DomElement|string}  [args.filterElement]         - custom filter element (f:And, f:Or, f:Not, f:Expression) in wrs-filter format, see filter-1.0.0.xsd
   *     or a string as required by {@link bcdui.wrs.wrsUtil.parseFilterExpression} `filterElement: 'ctr='DE' and (product='AMS' or product='WWS')`
   *     or the result of it `filterElement: bcdui.wrs.wrsUtil.parseFilterExpression(region='Asia' and ctr='${{}}', "People's Republic of China")`- note that this allows filling in values without escaping issues.
   * @param {Object}                                        [args.saveOptions]         - An object, with the following elements
   * @param {chainDef}                                      [args.saveOptions.saveChain]              - The definition of the transformation chain
   * @param {Object}                                        [args.saveOptions.saveParameters]         - An object, where each property holds a DataProvider, used as a transformation parameters.
   * @param {boolean}                                       [args.saveOptions.reload=false]           - Useful especially for models of type SimpleModel for refreshing from server after save
   * @param {function}                                      [args.saveOptions.onSuccess]              - Callback after saving (and optionally reloading) was successfully finished
   * @param {function}                                      [args.saveOptions.onFailure]              - Callback on failure, is called if error occurs, with msg, jqXHR (for its HTTP status, not given for a SOAP fault in a successful response), textStatus, errorThrown. These are also available in lastFailureStatus of the model
   * @param {function}                                      [args.saveOptions.onWrsValidationFailure] - Callback on serverside validate failure, if omitted the onFailure is used in case of validation failures
   * @param {bcdui.core.DataProvider}                       [args.saveOptions.urlProvider]            - DataProvider holding the request url (by default taken from the underlying simple model url)
   * @example
   * // Get a list of authors
   * let authors = new bcdui.core.AutoModel({ bindingSetId: 'books', bRefs: 'author', isDistinct: 'true' });
   * // Read values for bindingItems 'author', 'title' and 'year' from BindingSet 'books' for 'DE' from database
   * var am = new bcdui.core.AutoModel({ bindingSetId: "books", bRefs: "author title year", filterElement: "country='DE'" });
   * // Show data
   * let rnd = new bcdui.core.Renderer({inputModel: am, targetHtml: "#myDataDiv"});
   * // Read/write values with JavaScript from DataProvider
   * am.onceReady({ executeIfNotReady: true, onSuccess: () => {
   *   let descartesBooks = am.tblSelect({ filter: { author: "Descartes" }, columns: ['title', 'year'] });
   *   ...
   *   // Add a row and save it
   *   am.tblInsert({ wrsC: {author: 'Descartes', title: "Principles of Philosophy", year: "1644"} });
   *   am.sendData();
   * }});
   */
  constructor(args)
    {
      if( !args.reqDocChain && (typeof args.reqDocStyleSheetUrl == "undefined" || args.reqDocStyleSheetUrl == null || !args.reqDocStyleSheetUrl.trim() )) {
        // No stylesheet URL means the default requestDocumentBuilder.xslt is used
        args.reqDocStyleSheetUrl = (bcdui.config.jsLibPath + "wrs/requestDocumentBuilder.xslt");
      }

      var statusModel = args.statusModel||bcdui.wkModels.guiStatus;

       // create the model wrapper that creates web row set request
       var params  = {
           bindingSetId: args.bindingSetId,
           bRefs:        args.bRefs,
           filterBRefs:  args.filterBRefs ,
           orderByBRefs:  args.orderByBRefs ,
           groupByBRefs:  args.groupByBRefs,
           mandatoryFilterBRefs: args.mandatoryfilterBRefsSubset || args.mandatoryFilterBRefsSubset,
           isDistinct:   args.isDistinct ,
           useCaptions:  args.useCaptions,
           statusModel:  statusModel,
           maxRows:      typeof args.maxRows != "undefined" ? args.maxRows : -1 };
       jQuery.extend( params, args.reqDocParameters || {} );

       // handle initialFilterBRefs via JSDataProvider
       if(args.initialFilterBRefs){
         var hasBeenRun = false;
         var dataLink = new bcdui.core.JsDataProvider({
           doAllwaysRefresh : true,
           callback : function(initialFilterBRefs){
             // reset value once we have been used once
             if(hasBeenRun)return "";
             hasBeenRun = true;
             return initialFilterBRefs;
           }.bind(undefined, args.initialFilterBRefs)
         });
         params.initialFilterBRefs = dataLink;
       }

       if (typeof args.additionalFilterXPath != "undefined" && args.additionalFilterXPath != null && ! !args.additionalFilterXPath.trim()) {
         var modelParams = bcdui.factory._extractXPathAndModelId(args.additionalFilterXPath);
         args.additionalFilterXPath = modelParams.xPath;
         args.additionalFilterModel = bcdui.factory.objectRegistry.getObject(modelParams.modelId); 
         params.additionalFilterXPath = new bcdui.core.DataProviderWithXPathNodes({ source: args.additionalFilterModel, xPath: args.additionalFilterXPath});
       }

       if (typeof args.additionalPassiveFilterXPath != "undefined" && args.additionalPassiveFilterXPath != null && ! !args.additionalPassiveFilterXPath.trim()) {
         var modelParamsPassive = bcdui.factory._extractXPathAndModelId(args.additionalPassiveFilterXPath);
         args.additionalPassiveFilterXPath = modelParamsPassive.xPath;
         args.additionalPassiveFilterModel = bcdui.factory.objectRegistry.getObject(modelParamsPassive.modelId);
         params.additionalPassiveFilterXPath = new bcdui.core.DataProviderWithXPathNodes({ source: args.additionalPassiveFilterModel, xPath: args.additionalPassiveFilterXPath });
       }

       // take provided chain (or stylesheet) and append the last step to merge .filterElement, if such was provided
       var wrapperChain = args.reqDocChain || args.reqDocStyleSheetUrl;

       if(!Array.isArray(wrapperChain)){
         wrapperChain = [wrapperChain];
       }

       if(args.filterElement){
         if( typeof args.filterElement === "string" ) args.filterElement = bcdui.wrs.wrsUtil.parseFilterExpression(args.filterElement);
         wrapperChain = wrapperChain.concat(doc => {
           doc.selectSingleNode("//f:Filter").appendChild(doc.importNode(args.filterElement.selectSingleNode("f:*"), true))
           return doc;
         });
       }

       var wrapperArgs = {
         chain: wrapperChain,
         inputModel: statusModel,
         parameters: params,
         statusModel: statusModel,
         statusModelEstablished: args.statusModelEstablished
       };

       var wrapper = new bcdui.core.ModelWrapper(wrapperArgs);

       var simpleModelArgs = {
           url: new bcdui.core.RequestDocumentDataProvider( { requestModel: wrapper, modelUrl: args.url, uri: args.uri } )
         , isAutoRefresh: args.isAutoRefresh
         , debug: args.debug
         , saveOptions: args.saveOptions
       };
       if (args.id)
         jQuery.extend( simpleModelArgs, {id: args.id} );  // if we have a given Id, use it 

       // create the desired model and inject the model wrapper as request document
       super(simpleModelArgs);

       this.disposables = []; // collect those objects we need to care about upon destroy
       this.disposables.push(wrapper);

       // create the xpath for gui status data listener from given filter Refs
       if (typeof args.filterBRefs != "undefined" && args.filterBRefs != null && !!args.filterBRefs.trim()) {
         var filters = args.filterBRefs.split(" ");
         var xpath = "/*/f:Filter//f:Expression"
         for(var i = 0; i < filters.length; i++){
           if (i == 0 ) { xpath = xpath  +'['}
           if (i > 0 ){ xpath =  xpath + " or "; }
           xpath = xpath + " @bRef = '" + filters[i] + "'";
         }
         if (filters.length > 0 ) {  xpath = xpath + " ]";}

         // create listener that updates the model wrapper if filters were changed
         if( args.isAutoRefresh ) {
           bcdui.factory.addDataListener({
             idRef: statusModel.id,
             trackingXPath: xpath,
             listener: function() {
               wrapper.execute(true);
             }
           });
         }
       }

       if (args.additionalFilterXPath && args.additionalFilterModel) {
         if (args.isAutoRefresh){
         // create listener that updates the model wrapper if filters were changed
           bcdui.factory.addDataListener({
             idRef: args.additionalFilterModel.id,
             trackingXPath: args.additionalFilterXPath,
             // instead of wrapper execution, set status to dirty
             listener: function() {
               wrapper.execute(true);
             }
           });
         }
       }
    }

    /**
     * @inheritDoc
     */
    getClassName() { return "bcdui.core.AutoModel"}

    /**
     * @description Destroys the AutoModel and all sub-objects
     */
    destroy() {
      // destroy those we created
      this.disposables.forEach(d => d.destroy());
      // propagate
      super.destroy();
    }
};

export const bcduiExport_AutoModel = bcdui.core.AutoModel;
